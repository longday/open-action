package io.longday.openaction.rsdk

import android.bluetooth.BluetoothDevice
import android.os.Binder
import android.os.SystemClock
import android.text.format.DateUtils
import io.longday.openaction.camera.CameraClock
import io.longday.openaction.cameraPrefs
import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import io.longday.openaction.R
import io.longday.openaction.core.ErrorReports
import io.longday.openaction.core.FileLog
import io.longday.openaction.core.LinkEnd
import io.longday.openaction.core.ReportEvent
import io.longday.openaction.core.ReportField
import io.longday.openaction.core.LaunchReconnect
import io.longday.openaction.core.SavedCameras
import io.longday.openaction.core.BatteryHistory
import io.longday.openaction.core.BatterySeries
import io.longday.openaction.core.describeFailure
import io.longday.openaction.export.ExportService
import io.longday.openaction.net.ParkedCamera
import io.longday.openaction.rsdk.GpsSyncState.Failure
import io.longday.openaction.rsdk.GpsSyncState.FailureKind
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Foreground service for R-SDK **GPS sync**: connects to the camera over BLE (R-SDK, not the media
 * path), streams the phone's GPS into it, and shows a live notification (mode / recording / GPS
 * health) with a Stop action. Foreground + `location` type is what lets Android keep feeding us
 * location while the app is backgrounded.
 */
class GpsService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private val links = CameraLinks<RsdkController>()
    private lateinit var reminders: RecordingReminders
    private val noticeSchedule = NoticeSchedule()
    private var noticesSent = 0
    private var sentNotice: Notice? = null
    private var sentBattery: Int? = null
    private class Session(
        val device: BluetoothDevice, val name: String, val slot: Int, val modelId: Int?,
        val launch: LaunchReconnect.Recovery.Attempt?,
    ) {
        val retry = ReconnectSession()
        var readings: CameraReadings? = null
        /** The last position the camera link accepted. */
        var sentPosition: GpsPosition? = null
        val sleep = SleepIntent()
        var timeout: Runnable? = null
        var retryTask: Runnable? = null
        var numericExpiry: Runnable? = null
        var key: CameraLinks.Key? = null
        var phase = GpsSyncState.Phase.STARTING
        var everConnected = false
        val openedAt = SystemClock.elapsedRealtime()
        var connectedAt = 0L
        var recording = false
    }

    private val peers = RemotePeers<Session>()
    private val currentKey get() = peers.selected?.value?.key
    private val connected get() = links.ready(currentKey) != null
    private var locationManager: LocationManager? = null
    private var gpsCadence = GpsCadence.ONE
    private var locationDenied = false
    /** Entered the foreground without the app on screen, so Android gives no location until the app is opened. */
    private var unattended = false
    private var wantedCadence = GpsCadence.ONE
    private var lastHealthUpdate = 0L
    private var lastHealthLog = 0L

    private var latest: Location? = null
    private var satellites = 0

    private var pushes = 0

    // One foreground service and location subscription; one independent BLE link per camera.
    private var started = false
    /** In the foreground without a link, looking for a camera. */
    private var search: CameraSearch? = null
    private var foreground = false
    private val phoneBatteryTick = object : Runnable {
        override fun run() {
            if (!started) return
            BatteryHistory.phone(this@GpsService)
            for (peer in peers.values) {
                if (peer.value.phase == GpsSyncState.Phase.ACTIVE) BatteryHistory.checkpoint(this@GpsService, peer.address)
            }
            main.postDelayed(this, BatterySeries.INTERVAL)
        }
    }

    /**
     * The newest fix, but only if it's actually recent. `getLastKnownLocation` can hand back a fix
     * that's hours old, and if provider updates never arrive we'd otherwise stream that one stale
     * position at 1 Hz for the whole recording — which is exactly the "only the start location"
     * symptom. Mirrors the demo's `is_current_gps_data_valid()` gate. Age is measured from the fix's
     * own timestamp, so a stale seed can never masquerade as live.
     */
    private fun freshFix(maxAgeMs: Long = GpsPosition.MAX_AGE_MS): Location? {
        val loc = latest ?: return null
        return loc.takeIf { fixAgeMs(it) in 0..maxAgeMs }
    }

    // Location UTC and the phone wall clock can disagree even for a newly delivered fix.
    private fun fixAgeMs(loc: Location) =
        SystemClock.elapsedRealtime() - loc.elapsedRealtimeNanos / 1_000_000L

    // The cadence limits packet attempts, not the phone GNSS or the camera track rate.
    private val pushTick = object : Runnable {
        private var previous: Location? = null
        private lateinit var position: GpsPosition

        override fun run() {
            val loc = freshFix()
            if (loc != null) {
                if (previous !== loc) {
                    position = GpsPosition(loc.latitude, loc.longitude, if (loc.hasAccuracy()) loc.accuracy else null,
                        loc.elapsedRealtimeNanos / 1_000_000L)
                    previous = loc
                }
                for (peer in peers.values) {
                    val session = peer.value
                    if (session.sleep.pending(session.key)) continue
                    val transport = links.ready(session.key)?.transport ?: continue
                    val ok = transport.sendGps(buildGpsFrame(transport, loc, position))
                    session.sentPosition = if (ok) position else null
                    pushes++
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastHealthLog >= 15_000) {
                        lastHealthLog = now
                        log("GPS: attempts=$pushes fixAge=${fixAgeMs(loc)}ms " +
                            "sats=$satellites slot=${peer.slot} write=${if (ok) "ok" else "FAILED"}")
                    }
                }
            }
            gpsCadence.intervalMs?.let { main.postDelayed(this, it) }
        }
    }

    private val locListener = LocationListener { loc ->
        // Keep the freshest fix, but don't let a coarse network fix stomp a good, recent GPS one.
        val cur = latest
        if (cur != null && fixAgeMs(cur) in 0L until 5_000L &&
            loc.hasAccuracy() && cur.hasAccuracy() && loc.accuracy > 3f * cur.accuracy
        ) return@LocationListener
        latest = loc
        val now = SystemClock.elapsedRealtime()
        if (now - lastHealthUpdate >= 1_000) {
            lastHealthUpdate = now
            updateNotification()
        }
    }

    @SuppressLint("MissingPermission")
    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            var used = 0
            for (i in 0 until s.satelliteCount) if (s.usedInFix(i)) used++
            satellites = used
        }
    }

    /**
     * Log to logcat **and** the "Save logs" file. Field-testing GPS means the phone is out of reach
     * of adb, so everything the R-SDK session says has to survive in the file. Health only — never
     * coordinates (see [buildGpsFrame]); these files get shared around.
     */
    private fun log(s: String) {
        Log.i("Open Action", s)
        FileLog.write(s)
    }

    override fun onCreate() {
        super.onCreate()
        reminders = RecordingReminders(this, main, links, ::log)
        FileLog.activity = ::activity
        // The Activity may never have run (or be long gone) — open the log ourselves if enabled.
        FileLog.startIfEnabled(this)
        getSystemService(NotificationManager::class.java).run {
            createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel_gps), NotificationManager.IMPORTANCE_LOW))
            // Version 0.3.43 had a second one.
            deleteNotificationChannel("recording")
        }
    }

    private fun activity(): String {
        val searching = search
        return when {
            searching != null -> "looking for the camera in the background, ${searching.summary()}"
            !started -> "waiting for the camera, the app on screen looks for it"
            connected -> "camera connected, " + when (links.get(currentKey)?.freshNumeric(SystemClock.elapsedRealtime())?.recording) {
                true -> "recording"
                false -> "not recording"
                null -> "recording unknown"
            }
            else -> "connecting to the camera"
        }
    }

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            peers.values.forEach { LaunchReconnect.disconnected(it.address) }
            if (!started && screenChanged != null) declined = true
            stop()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_END_STANDBY) {
            if (!started) idle()
            return restart()
        }
        val auto = intent?.action == ACTION_LAUNCH
        if (auto && started) return restart()
        if (intent == null) {
            // Android restarts the service after ending the process.
            if (!started) unattendedIntent(this)?.let { return onStartCommand(it, flags, startId) }
            if (!started) stopSelf()
            return START_NOT_STICKY
        }
        val requested = if (auto) {
            val addresses = intent.getStringArrayListExtra(EXTRA_ADDRESSES).orEmpty()
            val names = intent.getStringArrayListExtra(EXTRA_NAMES).orEmpty()
            val models = intent.getIntArrayExtra(EXTRA_MODELS) ?: intArrayOf()
            val byAddress = addresses.withIndex().associate { (i, address) ->
                address to RemoteCameraTarget(address, names.getOrNull(i) ?: address, models.getOrNull(i))
            }
            // A disconnect or forget may have won while the automatic start was queued.
            LaunchReconnect.presence.eligible(addresses, LaunchReconnect.enabled(this)).mapNotNull(byAddress::get)
        } else listOfNotNull(intent.getStringExtra(EXTRA_MAC)?.let(LaunchReconnect::address)
            ?.let { RemoteCameraTarget(it, intent.getStringExtra(EXTRA_NAME) ?: it, intent.getIntExtra(EXTRA_MODEL, 0)) })
        if (requested.isEmpty()) {
            if (!started) stopSelf()
            return START_NOT_STICKY
        }
        // The search waits for Bluetooth.
        if (if (intent.action == ACTION_SEARCH) !bluetoothAllowed(this) else !bluetoothReady(this)) {
            GpsSyncState.reportFailure(Failure(FailureKind.BLUETOOTH_UNAVAILABLE))
            if (!started) stopSelf()
            return START_NOT_STICKY
        }
        val waiting = when (intent.action) {
            ACTION_STANDBY -> R.string.gps_notif_standby
            ACTION_SEARCH -> R.string.gps_notif_search
            else -> null
        }
        if (started && waiting != null) return restart()
        if (!started) {
            wantedCadence = GpsCadence.fromStored(intent.getIntExtra(EXTRA_GPS_RATE, 1))
            unattended = intent.getBooleanExtra(EXTRA_UNATTENDED, false)
            locationDenied = wantedCadence != GpsCadence.OFF && (unattended || !locationGranted(this))
            gpsCadence = if (locationDenied) GpsCadence.OFF else wantedCadence
            cameraName = requested.first().name
            try {
                startForegroundCompat(waiting)
            } catch (e: SecurityException) {
                FileLog.failure("GPS sync: foreground permission", e)
                GpsSyncState.reportFailure(Failure(FailureKind.FOREGROUND_DENIED))
                stop()
                return START_NOT_STICKY
            } catch (e: IllegalStateException) {
                FileLog.failure("GPS sync: enter foreground", e)
                GpsSyncState.reportFailure(Failure(FailureKind.FOREGROUND_NOT_ALLOWED))
                stop()
                return START_NOT_STICKY
            }
        }
        foreground = true
        if (intent.action == ACTION_SEARCH) idle()
        if (waiting != null) return restart()
        endSearch()
        val added = mutableListOf<RemotePeers.Peer<Session>>()
        for ((address, name, model) in requested) {
            if (peers.select(address)) continue
            if (peers.full) break
            val launch = LaunchReconnect.recovery.begin(address, auto)
            val device = runCatching {
                val adapter = checkNotNull(getSystemService(BluetoothManager::class.java)?.adapter) { "No Bluetooth adapter" }
                adapter.getRemoteDevice(address)
            }.onFailure {
                log("GPS sync: get remote device failed (${it.javaClass.simpleName})")
                GpsSyncState.connectionFailed(RemoteCameraTarget(address, name, model), launch)
            }.getOrNull() ?: continue
            peers.add(address) { slot -> Session(device, name, slot, model, launch) }?.let(added::add)
        }
        if (peers.isEmpty) {
            stop()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            screenChanged = ::onScreenChanged
            phoneBatteryTick.run()
            startLocation()
        }
        if (auto) peers.select(peers.values.first().address)
        publishSelected()
        for (peer in added) connect(peer, peer.value.retry.begin(), retry = false)
        return restart()
    }

    private fun restart() = if (foreground) START_STICKY else START_NOT_STICKY

    /** The app is on screen now, so a connection made without it can send the location. */
    private fun gainLocation() {
        if (!unattended || wantedCadence == GpsCadence.OFF || !locationGranted(this)) return
        gpsCadence = wantedCadence
        locationDenied = false
        unattended = false
        runCatching { startForegroundCompat() }.onFailure {
            FileLog.failure("GPS sync: add location", it)
            gpsCadence = GpsCadence.OFF
            locationDenied = true
            unattended = true
            return
        }
        startLocation()
        updateNotification()
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (locationDenied) {
            if (unattended) log("GPS: no location until the app is opened") else {
                log("GPS: location permission denied")
                GpsSyncState.reportFailure(Failure(FailureKind.LOCATION_UNAVAILABLE))
            }
        }
        // Subscribe to EVERY provider we can, not just GPS: on many devices GPS_PROVIDER delivers
        // sparsely (or not at all once backgrounded), which used to leave us pushing the seeded
        // last-known fix for the whole recording.
        val intervalMs = gpsCadence.intervalMs
        locationManager = if (intervalMs == null) null else (getSystemService(LOCATION_SERVICE) as LocationManager).also { lm ->
            val wanted = buildList {
                if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
                add(LocationManager.GPS_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
            }
            val live = wanted.filter { p ->
                runCatching { lm.requestLocationUpdates(p, intervalMs, 0f, locListener, mainLooper); true }
                    .getOrElse { log(describeFailure("GPS: subscribe to $p", it)); false }
            }
            log("GPS: subscribed to providers=$live")
            if (live.isEmpty()) GpsSyncState.reportFailure(Failure(FailureKind.LOCATION_UNAVAILABLE))
            runCatching { lm.registerGnssStatusCallback(gnssCallback, main) }
                .onFailure { FileLog.failure("GPS: register satellite callback", it) }
                .onSuccess { if (!it) log("GPS: satellite callback rejected") }
            // Seed only for the notification — freshFix() decides whether it's recent enough to send.
            latest = wanted.firstNotNullOfOrNull { p ->
                runCatching { lm.getLastKnownLocation(p) }
                    .onFailure { FileLog.failure("GPS: last known location from $p", it) }.getOrNull()
            }
        }

        main.removeCallbacks(pushTick)
        intervalMs?.let { main.postDelayed(pushTick, it) }
    }

    // GattSetup owns the link and setup deadlines; RsdkController bounds approval.
    private fun connect(peer: RemotePeers.Peer<Session>, token: Long, retry: Boolean) {
        val session = peer.value
        val key = CameraLinks.Key(peer.address, token)
        fun link() = links.get(key)?.takeIf {
            started && peers[peer.address] === peer && session.key === key && session.retry.isCurrent(token)
        }
        val listener = object : RsdkController.Listener {
            override fun onLog(s: String) = log(s)

            override fun onConnected() {
                val current = link() ?: return
                if (!session.retry.connected(token, SystemClock.elapsedRealtime())) return
                current.markConnected()
                reminders.refresh()
                BatteryHistory.connected(this@GpsService, peer.address)
                val prefs = cameraPrefs
                SavedCameras(prefs).remoteConnected(peer.address)
                session.readings = CameraReadings(prefs, peer.address)
                session.everConnected = true
                session.connectedAt = SystemClock.elapsedRealtime()
                ErrorReports.note(ReportEvent.CAMERA_CONNECTED, ReportField.RETRY of retry,
                    ReportField.AFTER_MS of (session.connectedAt - session.openedAt).toInt())
                LaunchReconnect.recovery.clear(peer.address)
                LaunchReconnect.presence.clear(peer.address)
                CameraWake.recentSleep.clear(key.address)
                session.phase = GpsSyncState.Phase.ACTIVE
                publishSelected()
            }

            override fun onStatus(status: RsdkProtocol.CameraStatus) {
                val current = link() ?: return
                val now = SystemClock.elapsedRealtime()
                val recordingChanged = current.observeNumeric(status, now)
                reminders.refresh()
                status.recording?.takeIf { it != session.recording }?.let {
                    session.recording = it
                    ErrorReports.note(if (it) ReportEvent.RECORDING_STARTED else ReportEvent.RECORDING_ENDED)
                }
                session.sleep.observe(key, now)
                observeReadings(session, key, status, recordingChanged)
                if (current.connected) status.battery?.let { level ->
                    BatteryHistory.record(this@GpsService, BatterySeries.camera(peer.address), level)
                }
                if (current.connected) status.sdRemainingMb?.let { freeMb ->
                    BatteryHistory.recordStorage(this@GpsService, peer.address, freeMb)
                }
                if (peer.address == peers.selectedAddress) {
                    publishSelected()
                    // Identical telemetry still extends the mode-switch freshness window.
                    binder.modeChanged()
                } else updateNotification()
            }

            override fun onModeInfo(info: RsdkProtocol.ModeInfo) {
                val current = link() ?: return
                current.text = info
                session.sleep.observe(key, SystemClock.elapsedRealtime())
                session.readings?.mode(info)
                if (peer.address == peers.selectedAddress) publishSelected()
            }

            override fun onClock(accepted: Boolean) = SavedCameras(cameraPrefs).clockAnswered(peer.address, accepted)

            override fun onDisconnected() = linkLost(peer, key, "Bluetooth disconnected")

            override fun onSilent(switchedOff: Boolean) {
                link() ?: return
                log("Remote: slot ${peer.slot}, camera ${if (switchedOff) "switched off" else "stopped answering"}; closing this link")
                if (switchedOff) ErrorReports.note(ReportEvent.CAMERA_SWITCHED_OFF)
                else ErrorReports.problem(ReportEvent.CAMERA_SILENT, *linkValues(session))
                LaunchReconnect.switchedOff(peer.address)
                CameraWake.recentSleep.mark(peer.address, session.modelId, SystemClock.elapsedRealtime())
                GpsSyncState.reportFailure(Failure(FailureKind.LINK_LOST, session.name))
                removePeer(peer.address)
            }

            override fun onFailed(reason: String, approvalFailed: Boolean) =
                linkLost(peer, key, reason, approvalFailed)
        }
        val clock = if (!retry && !CameraProbe.justAnswered(peer.address) && session.modelId == 0xFF55 && cameraPrefs.contains("pass_${peer.address}")) {
            remoteClocks.getOrPut(peer.address) { CameraClock() }
        } else null
        val transport = RsdkController(
            this, listener, cameraSlot = peer.slot, retrySetup = !retry,
            clockSchedule = clock?.takeIf { it.due(SystemClock.elapsedRealtime()) },
            answerWithinMs = AUTO_ANSWER_MS.takeIf { session.launch != null && SavedCameras(cameraPrefs).remoteKnown(peer.address) },
        )
        links.open(key, transport)
        session.key = key
        runCatching { transport.connect(session.device) }
            .onFailure {
                log("GPS sync: connect slot ${peer.slot} failed (${it.javaClass.simpleName})")
                linkLost(peer, key, "Camera connection unavailable")
            }
    }

    private fun linkLost(
        peer: RemotePeers.Peer<Session>, key: CameraLinks.Key, reason: String, approvalFailed: Boolean = false,
    ) {
        val session = peer.value
        if (!started || peers[peer.address] !== peer || key !== session.key ||
            !session.retry.isCurrent(key.generation)) return
        log("Remote: slot ${peer.slot}, $reason")
        val now = SystemClock.elapsedRealtime()
        if (session.sleep.pending(key)) {
            log("Remote: slot ${peer.slot}, the camera fell asleep as requested")
            LaunchReconnect.switchedOff(peer.address)
            removePeer(peer.address)
            return
        }
        val retry = if (approvalFailed) {
            session.retry.approvalFailed(key.generation, peer.address, LaunchReconnect.presence)
            null
        } else if (!session.everConnected || bluetoothReady(this)) {
            session.retry.lost(key.generation, now, reason)
        } else null
        val values = linkValues(session) + listOfNotNull(ReportField.REASON of LinkEnd.of(reason), ReportField.GIVEN_UP of (retry == null),
            LinkEnd.status(reason)?.let { ReportField.STATUS of it })
        // A camera that is off or out of range also fails to connect.
        if (retry == null && (session.everConnected || approvalFailed)) ErrorReports.problem(ReportEvent.LINK_LOST, *values)
        else ErrorReports.note(ReportEvent.LINK_LOST, *values)
        closeTransport(session)
        cancelTimeout(session)
        if (retry == null) {
            if (session.everConnected) GpsSyncState.reportFailure(Failure(FailureKind.LINK_LOST, session.name))
            else GpsSyncState.connectionFailed(RemoteCameraTarget(peer.address, session.name, session.modelId), session.launch)
            if (!approvalFailed && SavedCameras(cameraPrefs).remoteKnown(peer.address)) LaunchReconnect.presence.sleep(peer.address)
            removePeer(peer.address)
            return
        }
        session.phase = GpsSyncState.Phase.RECONNECTING
        publishSelected()
        session.retryTask = Runnable {
            session.retryTask = null
            if (started && peers[peer.address] === peer && session.retry.beginRetry(retry.token)) {
                connect(peer, retry.token, retry = true)
            }
        }.also { main.postDelayed(it, retry.delayMs) }
    }

    private fun linkValues(session: Session) = arrayOf(
        ReportField.CONNECTED_S of (if (session.connectedAt == 0L) 0 else ((SystemClock.elapsedRealtime() - session.connectedAt) / 1000).toInt()),
        ReportField.RECORDING of session.recording)

    private fun cancelTimeout(session: Session) {
        session.timeout?.let(main::removeCallbacks)
        session.timeout = null
    }

    private fun observeReadings(session: Session, key: CameraLinks.Key, status: RsdkProtocol.CameraStatus,
        recordingChanged: Boolean) {
        val readings = session.readings
        val before = readings?.freshFields
        readings?.numeric(status)
        if (key !== currentKey && (recordingChanged || before != readings?.freshFields)) GpsSyncState.readingsChanged()
        if (session.numericExpiry != null) return
        val expiry = object : Runnable {
            override fun run() {
                val link = links.get(key) ?: return
                val at = link.numericAtMs ?: return
                val remaining = at + CameraLinks.NUMERIC_FRESH_MS + 1 - SystemClock.elapsedRealtime()
                if (remaining > 0) {
                    main.postDelayed(this, remaining)
                    return
                }
                session.numericExpiry = null
                val before = session.readings?.freshFields
                session.readings?.expireNumeric()
                val previous = GpsSyncState.remoteStatus
                if (key === currentKey) publishSelected()
                // A mode update may already have published the expired remote before this callback.
                if (before != session.readings?.freshFields && previous == GpsSyncState.remoteStatus) {
                    GpsSyncState.readingsChanged()
                }
            }
        }
        session.numericExpiry = expiry
        expiry.run()
    }

    private fun closeTransport(session: Session) {
        session.numericExpiry?.let(main::removeCallbacks)
        session.numericExpiry = null
        session.readings?.flush()
        session.readings = null
        session.sentPosition = null
        val key = session.key
        if (key != null) BatteryHistory.checkpoint(this, key.address, closing = true)
        if (key != null && links.ready(key) != null) {
            BatteryHistory.record(this, BatterySeries.camera(key.address), null)
        }
        session.sleep.clear(key)
        val transport = links.close(session.key)
        if (started) reminders.refresh()
        session.key = null
        transport?.disconnect()
    }

    private fun dispose(session: Session) {
        session.retry.stop()
        session.retryTask?.let(main::removeCallbacks)
        session.retryTask = null
        cancelTimeout(session)
        closeTransport(session)
    }

    private fun removePeer(address: String) {
        val peer = peers.remove(address) ?: return
        dispose(peer.value)
        if (peers.isEmpty) idle() else publishSelected()
    }

    /**
     * Stays in the foreground without a link while there are cameras to look for: on screen the app looks for them,
     * without it [search] does. Android gives no location to a service that enters the foreground on a locked phone.
     */
    private fun idle() {
        endSearch()
        val targets = searchTargets(this)
        if (!foreground || targets.isEmpty() || declined) return stop()
        started = false
        reminders.reset()
        main.removeCallbacks(pushTick)
        main.removeCallbacks(phoneBatteryTick)
        releaseLocation()
        cameraName = targets.first().name
        screenChanged = ::onScreenChanged
        if (!screenVisible) search(targets)
        send(R.string.gps_notif_search)
        GpsSyncState.set(GpsSyncState.Phase.STOPPED)
    }

    private fun search(targets: List<RemoteCameraTarget>) {
        search = CameraSearch(this, targets.mapTo(mutableSetOf()) { it.address }, ::log,
            busy = { ExportService.holdsCamera || ParkedCamera.held },
            found = { address ->
                LaunchReconnect.presence.clear(address)
                onStartCommand(launchIntent(this, targets.filter { it.address == address }, wantedCadence)
                    .putExtra(EXTRA_UNATTENDED, unattended), 0, 0)
            }).also { it.start() }
    }

    private fun endSearch() {
        search?.stop()
        search = null
    }

    /** [free] means that nothing in the app uses the camera. */
    private fun onScreenChanged(free: Boolean) {
        if (started && screenVisible) gainLocation()
        if (started || ExportService.holdsCamera) return
        if (screenVisible || free) idle() else stop()
    }

    private fun publishSelected() {
        val selected = peers.selected ?: return
        cameraName = selected.value.name
        GpsSyncState.setSelected(
            selected.value.phase, cameraName, selected.address,
            peers.values.associate { it.address to it.value.phase },
            links.get(currentKey)?.telemetry(SystemClock.elapsedRealtime()) ?: GpsSyncState.RemoteStatus(),
        )
        updateNotification()
    }

    // ---- GPS frame from a phone fix ------------------------------------------
    /**
     * The camera stores `hour_minute_second` as a **bare local wall-clock** — the protocol carries no
     * timezone field at all (DJI's own reference demo hardcodes `hour + 8` for UTC+8). So we stamp the
     * phone's local time and the recorded time is only as right as the phone's timezone; log the
     * offset once, so a mismatch is diagnosable.
     */
    private fun logTimeZoneOnce() {
        if (tzLogged) return
        tzLogged = true
        val tz = TimeZone.getDefault()
        val offMin = tz.getOffset(System.currentTimeMillis()) / 60000
        log("GPS: stamping local wall-clock at UTC%+03d:%02d; protocol has no timezone field"
            .format(offMin / 60, kotlin.math.abs(offMin % 60)))
    }
    private var tzLogged = false

    private fun buildGpsFrame(rsdk: RsdkController, loc: Location, position: GpsPosition): ByteArray {
        logTimeZoneOnce()
        // Stamp **now**, not the fix's own timestamp.
        //
        // The camera writes this value into the video's telemetry track verbatim, once per sample, so
        // when the phone's fix stops updating — indoors, routinely — restamping the fix's time freezes
        // the recording's clock as well as its position. Two clips off an Action 6 came back with 119
        // and 63 samples all carrying a single identical timestamp, which is worse than a slightly
        // aged position: a frozen clock makes the whole track undatable, while a position up to
        // GpsPosition.MAX_AGE_MS old is what a GPS receiver would report anyway between fixes.
        //
        // When the fix is fresh the two are the same value; [freshFix] still decides whether the
        // position is fit to send at all, and the log carries the age so staleness stays visible.
        val cal = Calendar.getInstance()
        val ymd = (cal.get(Calendar.YEAR)) * 10000 + (cal.get(Calendar.MONTH) + 1) * 100 + cal.get(Calendar.DAY_OF_MONTH)
        val hms = cal.get(Calendar.HOUR_OF_DAY) * 10000 + cal.get(Calendar.MINUTE) * 100 + cal.get(Calendar.SECOND)
        // Split scalar speed + bearing into N/E components (cm/s); phone has no vertical velocity.
        val speedCmS = loc.speed * 100f
        val brg = Math.toRadians(loc.bearing.toDouble())
        val horizAcc = position.accuracyMm ?: 1000
        val vertAcc = if (loc.hasVerticalAccuracy()) (loc.verticalAccuracyMeters * 1000).roundToInt() else 1000
        val speedAcc = if (loc.hasSpeedAccuracy()) (loc.speedAccuracyMetersPerSecond * 100).roundToInt() else 10
        return rsdk.gpsFrame(
            yearMonthDay = ymd, hourMinuteSecond = hms,
            lon1e7 = position.lon1e7, lat1e7 = position.lat1e7,
            heightMm = if (loc.hasAltitude()) (loc.altitude * 1000).roundToInt() else 0,
            speedNorthCmS = (speedCmS * cos(brg)).toFloat(), speedEastCmS = (speedCmS * sin(brg)).toFloat(),
            speedDownCmS = 0f, vertAccMm = vertAcc, horizAccMm = horizAcc, speedAccCmS = speedAcc, satellites = satellites,
        )
    }

    // ---- Notification --------------------------------------------------------
    private var cameraName = ""
    override fun onBind(intent: Intent?): IBinder = binder

    inner class RemoteBinder : Binder() {
        internal fun effectiveGpsCadence(): GpsCadence = gpsCadence

        /** Whether any connected camera records, not only the selected one. */
        internal fun recording() = links.recording(SystemClock.elapsedRealtime())
        internal fun recording(address: String) =
            links.recording(peers[address]?.value?.key, SystemClock.elapsedRealtime())

        internal fun liveMode(address: String) =
            links.liveMode(peers[address]?.value?.key, SystemClock.elapsedRealtime())

        // Handler delays pause in deep sleep; elapsed report age does not.
        internal fun expireStaleReadings() {
            val now = SystemClock.elapsedRealtime()
            for (peer in peers.values) {
                val session = peer.value
                val expiry = session.numericExpiry ?: continue
                if (links.get(session.key)?.freshNumeric(now) != null) continue
                main.removeCallbacks(expiry)
                expiry.run()
            }
        }

        internal fun target(): CameraLinks.Key? = links.ready(currentKey)?.key
        internal fun sentPosition(key: CameraLinks.Key): GpsPosition? =
            if (key === currentKey && !sleepPending(key)) peers[key.address]?.value?.sentPosition else null
        internal fun freshFields(address: String) = peers[address]?.value?.readings?.freshFields.orEmpty()

        internal fun groupTargets(): List<RecordingGroup.Target> = peers.values.map {
            RecordingGroup.Target(it.value.name, links.ready(it.value.key)?.key)
        }

        private fun sleepPending(key: CameraLinks.Key): Boolean =
            peers[key.address]?.value?.sleep?.pending(key) == true

        private inline fun attempt(operation: String, send: () -> Boolean): Boolean =
            runCatching(send).onFailure { FileLog.failure("Remote: $operation", it) }.getOrDefault(false)

        internal fun requestGroup(targets: List<RecordingGroup.Target>, start: Boolean) =
            RecordingGroup.enqueue(links, targets.map { target ->
                if (target.key?.let(::sleepPending) == true) target.copy(key = null) else target
            }, start, RsdkController::requestRecording, onError = { FileLog.failure("Remote: group recording", it) })

        internal fun disconnectSelected(expectedAddress: String): Boolean =
            expectedAddress == peers.selectedAddress && disconnect(expectedAddress)

        internal fun disconnect(address: String): Boolean {
            if (peers[address] == null) return false
            LaunchReconnect.disconnected(address)
            removePeer(address)
            return true
        }

        internal fun request(key: CameraLinks.Key, start: Boolean): Boolean {
            if (key !== currentKey || sleepPending(key)) return false
            val link = links.ready(key) ?: return false
            return attempt("shutter") {
                val photo = link.numeric?.photoMode ?: (link.text?.name?.equals("PHOTO", ignoreCase = true) == true)
                if (photo) start && link.transport.requestPhoto()
                else link.dispatchRecording(start, RsdkController::requestRecording)
            }
        }

        internal fun requestGestureRecording(key: CameraLinks.Key, start: Boolean): Boolean {
            if (key !== currentKey || sleepPending(key)) return false
            val link = links.ready(key) ?: return false
            val isVideo = link.text?.name?.equals("VIDEO", ignoreCase = true)
                ?: (link.numeric?.mode == ShootingMode.VIDEO.wireId)
            if (!isVideo) return false
            return attempt("gesture recording") { link.dispatchRecording(start, RsdkController::requestRecording) }
        }

        internal fun requestSleep(key: CameraLinks.Key): Boolean {
            if (key !== currentKey || sleepPending(key)) return false
            val link = links.ready(key) ?: return false
            if (!SleepIntent.canRequest(link, SystemClock.elapsedRealtime())) return false
            val session = peers[key.address]?.value ?: return false
            if (!attempt("sleep") { link.transport.requestSleep() }) return false
            val queuedAt = SystemClock.elapsedRealtime()
            session.sleep.markQueued(key, queuedAt)
            CameraWake.recentSleep.mark(key.address, session.modelId, queuedAt)
            session.timeout = Runnable {
                if (session.key !== key || !session.sleep.pending(key)) return@Runnable
                session.timeout = null
                if (session.sleep.silent(key, SystemClock.elapsedRealtime())) {
                    log("Remote: no fresh status after sleep request; closing this link")
                    LaunchReconnect.switchedOff(key.address)
                    removePeer(key.address)
                } else {
                    session.sleep.clear(key)
                    CameraWake.recentSleep.clear(key.address)
                    modeChanged()
                }
            }.also { main.postDelayed(it, SleepIntent.SETTLE_MS) }
            modeChanged()
            return true
        }

        internal fun requestQuickSwitch(key: CameraLinks.Key): Boolean {
            if (key !== currentKey || sleepPending(key)) return false
            val link = links.ready(key) ?: return false
            if (link.numeric?.recording == true || link.numeric?.preRecording == true) return false
            ShootingMode.quickTarget(peers[key.address]?.value?.modelId, link.numeric)?.let {
                return requestMode(key, it)
            }
            return attempt("quick switch") { link.transport.requestQuickSwitch() }
        }

        internal fun canRequestHighlight(key: CameraLinks.Key?): Boolean =
            key != null && !sleepPending(key) && HighlightDispatch.eligible(
                links, key, currentKey, peers[key.address]?.value?.modelId,
                SystemClock.elapsedRealtime(),
            )

        internal fun requestHighlight(key: CameraLinks.Key): Boolean {
            if (sleepPending(key)) return false
            return HighlightDispatch.sendOnce(
                links, key, currentKey, peers[key.address]?.value?.modelId,
                SystemClock.elapsedRealtime(), RsdkController::requestHighlight,
                onError = { FileLog.failure("Remote: highlight", it) },
            )
        }

        internal val modeListeners = mutableSetOf<() -> Unit>()

        internal fun modeChanged() {
            for (listener in modeListeners) listener()
        }

        internal fun modeAvailability(key: CameraLinks.Key?): ModeSwitchState {
            if (key == null || key !== currentKey) return ModeSwitchState.noLink
            val session = peers[key.address]?.value ?: return ModeSwitchState.noLink
            return ShootingMode.switchState(links.ready(key), session.sleep, session.modelId,
                SystemClock.elapsedRealtime())
        }

        internal fun modeChoices(key: CameraLinks.Key?): List<ShootingMode> = modeAvailability(key).choices

        internal fun observedMode(key: CameraLinks.Key): ShootingMode? =
            if (key === currentKey) ShootingMode.observed(links.ready(key)?.numeric) else null

        internal fun requestMode(key: CameraLinks.Key, mode: ShootingMode): Boolean {
            if (mode !in modeChoices(key) || mode == observedMode(key)) return false
            val link = links.ready(key) ?: return false
            val model = peers[key.address]?.value?.modelId ?: return false
            return attempt("switch mode") { link.transport.requestMode(model, mode) }
        }
    }

    private val binder = RemoteBinder()

    private fun gpsHealthy(): Boolean {
        val loc = freshFix(HEALTH_MAX_AGE_MS) ?: return false
        return !loc.hasAccuracy() || loc.accuracy < 50f
    }

    /** What the notification says. Readings change all the time, so only their presence counts. The battery is separate. */
    private data class Notice(val title: String, val text: String, val open: PendingIntent, val readings: Boolean = false)

    /** [waiting] is the text while there is no link. */
    private fun notice(waiting: Int?): Notice {
        val withoutLocation = unattended && locationDenied
        if (waiting != null) return Notice(cameraName, getString(when {
            // Also without the location permission.
            waiting == R.string.gps_notif_standby && gpsCadence == GpsCadence.OFF -> R.string.gps_notif_standby_no_gps
            waiting == R.string.gps_notif_search && withoutLocation -> R.string.gps_notif_search_no_gps
            else -> waiting
        }), openApp())
        val recording = links.latestRecording()
        val state = getString(when {
            recording != null -> R.string.notice_recording
            GpsSyncState.phase == GpsSyncState.Phase.RECONNECTING -> R.string.dashboard_reconnecting
            !connected -> R.string.gps_notif_connecting
            links.get(currentKey)?.numeric?.preRecording == true -> R.string.dashboard_prerecord
            else -> R.string.notice_connected
        })
        val camera = recording?.let { peers[it.key.address]?.value?.name } ?: cameraName
        val gps = when {
            withoutLocation -> R.string.gps_notif_open_app
            locationDenied -> R.string.gps_notif_not_healthy
            else -> null
        }
        return Notice(state, listOfNotNull(camera, gps?.let { "GPS: ${getString(it)}" }).joinToString(" · "), openApp(),
            // Without repeated sending they would be out of date.
            readings = recording != null && noticeSettings().enabled)
    }

    /** Of the camera that the notification names. */
    private fun noticeBattery(waiting: Int?): Int? =
        if (waiting != null) null else (links.latestRecording() ?: links.ready(currentKey))?.numeric?.battery

    private fun buildNotification(notice: Notice, battery: Int?, waiting: Int?): Notification {
        val recording = links.latestRecording()?.numeric.takeIf { waiting == null }
        val time = recording?.takeIf { notice.readings }?.let { DateUtils.formatElapsedTime(it.recordTimeS.toLong()) }
        val text = listOfNotNull(
            notice.text,
            battery?.let { "$it%" },
            "GPS: ${getString(R.string.gps_notif_not_healthy)}".takeIf { notice.readings && gpsCadence != GpsCadence.OFF && !gpsHealthy() },
        ).joinToString(" · ")
        // A watch app signalled a new title, but not a new time in the text.
        return remoteNotification(listOfNotNull(notice.title, time).joinToString(" · "), text, notice.open,
            searching = waiting == R.string.gps_notif_search, recording?.let { NoticeTimer(it.recordTimeS, notice.title) })
    }

    private fun noticeSettings() = PulsePreferences(this).notices()

    private fun updateNotification() {
        if (!started) return
        val settings = noticeSettings()
        var due = false
        val repeating = noticeSchedule.update(SystemClock.elapsedRealtime(), links.latestRecordingMs(), settings) { due = true }
        if (due && noticesSent++ == 0) log("Notification: sent every ${settings.intervalSeconds} s while recording")
        if (!repeating && noticesSent > 0) {
            log("Notification: sent $noticesSent times while recording")
            ErrorReports.note(ReportEvent.NOTICES_ENDED, ReportField.COUNT of noticesSent,
                ReportField.INTERVAL_S of settings.intervalSeconds)
            noticesSent = 0
        }
        send(null, due)
    }

    /** Apps that pass notifications on to a watch act on every one sent, so one that says the same is not sent again. */
    private fun send(waiting: Int?, again: Boolean = false) {
        val notice = notice(waiting)
        val battery = noticeBattery(waiting)
        val drained = battery != null && sentBattery.let { it == null || abs(battery - it) >= BATTERY_STEP }
        if (!again && notice == sentNotice && !drained) return
        sentNotice = notice
        sentBattery = battery
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(notice, battery, waiting))
    }

    private fun startForegroundCompat(waiting: Int? = null) {
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
            (if (gpsCadence == GpsCadence.OFF) 0 else ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        val notice = notice(waiting)
        val battery = noticeBattery(waiting)
        startForeground(NOTIF_ID, buildNotification(notice, battery, waiting), types)
        sentNotice = notice
        sentBattery = battery
    }

    private fun releaseLocation() {
        val manager = locationManager ?: return
        locationManager = null
        runCatching { manager.removeUpdates(locListener) }
            .onFailure { FileLog.failure("GPS: remove updates", it) }
        runCatching { manager.unregisterGnssStatusCallback(gnssCallback) }
            .onFailure { FileLog.failure("GPS: unregister satellite callback", it) }
    }

    private fun stop() {
        started = false
        foreground = false
        screenChanged = null
        endSearch()
        reminders.reset()
        peers.values.forEach { peers.remove(it.address)?.let { p -> dispose(p.value) } }
        GpsSyncState.set(GpsSyncState.Phase.STOPPED) // service ending → UI unlocks
        main.removeCallbacks(pushTick)
        main.removeCallbacks(phoneBatteryTick)
        releaseLocation()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        FileLog.activity = null
        reminders.close()
        val wasStarted = started
        started = false
        screenChanged = null
        endSearch()
        peers.values.forEach { peers.remove(it.address)?.let { p -> dispose(p.value) } }
        main.removeCallbacks(pushTick)
        main.removeCallbacks(phoneBatteryTick)
        releaseLocation()
        if (wasStarted) GpsSyncState.set(GpsSyncState.Phase.STOPPED)
        super.onDestroy()
    }

    companion object {
        // A manual disconnect can recreate the service within seconds. Keep per-camera timing.
        private val remoteClocks = mutableMapOf<String, CameraClock>()
        internal const val CHANNEL = "gps_sync"
        private const val NOTIF_ID = 42
        private const val BATTERY_STEP = 5
        /** Tighter bound for the notification's "gps: healthy" readout. */
        private const val HEALTH_MAX_AGE_MS = 6_000L
        /** An automatic connection to a switched-off camera must not look like connecting for a minute. */
        private const val AUTO_ANSWER_MS = 10_000L
        const val ACTION_STOP = "io.longday.openaction.GPS_STOP"
        const val EXTRA_MAC = "mac"
        const val EXTRA_NAME = "name"

        private const val EXTRA_GPS_RATE = "gps_rate"
        private const val ACTION_LAUNCH = "io.longday.openaction.REMOTE_LAUNCH"
        private const val ACTION_STANDBY = "io.longday.openaction.REMOTE_STANDBY"
        private const val ACTION_SEARCH = "io.longday.openaction.REMOTE_SEARCH"
        private const val ACTION_END_STANDBY = "io.longday.openaction.REMOTE_END_STANDBY"
        private const val EXTRA_UNATTENDED = "unattended"
        private const val EXTRA_ADDRESSES = "addresses"
        private const val EXTRA_NAMES = "names"
        private const val EXTRA_MODELS = "models"
        private const val EXTRA_MODEL = "model"

        internal fun locationGranted(ctx: Context): Boolean =
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        private fun bluetoothAllowed(ctx: Context): Boolean {
            if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(
                    ctx, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                FileLog.warning("GPS sync: Bluetooth connect permission denied")
                return false
            }
            return true
        }

        @SuppressLint("MissingPermission")
        internal fun bluetoothReady(ctx: Context): Boolean {
            if (!bluetoothAllowed(ctx)) return false
            return runCatching {
                val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
                when {
                    adapter == null -> FileLog.warning("GPS sync: no Bluetooth adapter")
                    adapter.isEnabled -> return true
                    else -> FileLog.warning("GPS sync: Bluetooth turned off")
                }
                false
            }.onFailure { FileLog.failure("GPS sync: check Bluetooth", it) }.getOrDefault(false)
        }

        private inline fun startService(ctx: Context, intent: () -> Intent): Boolean {
            CameraProbe.cancel()
            ParkedCamera.close()
            return runCatching { ctx.startForegroundService(intent()) }
                .onFailure { FileLog.failure("GPS sync: start service", it) }.isSuccess
        }

        internal fun startOnLaunch(ctx: Context, peers: List<RemoteCameraTarget>, cadence: GpsCadence): Boolean =
            startService(ctx) { launchIntent(ctx, peers, cadence) }

        private fun launchIntent(ctx: Context, peers: List<RemoteCameraTarget>, cadence: GpsCadence) =
            Intent(ctx, GpsService::class.java).setAction(ACTION_LAUNCH)
                .putStringArrayListExtra(EXTRA_ADDRESSES, ArrayList(peers.map { it.address }))
                .putStringArrayListExtra(EXTRA_NAMES, ArrayList(peers.map { it.name }))
                .putExtra(EXTRA_MODELS, peers.map { it.modelId ?: 0 }.toIntArray())
                .putExtra(EXTRA_GPS_RATE, cadence.hertz)

        private var screenVisible = false
        /** Set while the service waits without a link. */
        private var screenChanged: ((free: Boolean) -> Unit)? = null
        /** The GPS setting and location permission that the waiting service was prepared with. */
        private var prepared: Pair<GpsCadence, Boolean>? = null
        /** The owner stopped looking from the notification. Holds until the app is opened again. */
        private var declined = false

        /** Cameras with Auto-connect. One that never connected to Remote would ask for approval on its own. */
        private fun searchTargets(ctx: Context): List<RemoteCameraTarget> {
            val saved = SavedCameras(ctx.cameraPrefs)
            val entries = saved.all()
            return LaunchReconnect.targets(entries.map { it.mac }, LaunchReconnect.enabled(ctx))
                .filter { LaunchReconnect.presence.searchable(it) && saved.remoteKnown(it) }
                .map { address ->
                    val entry = entries.first { it.mac.equals(address, true) }
                    RemoteCameraTarget(address, saved.alias(entry.mac) ?: entry.name, entry.modelId)
                }
        }

        internal fun screenShown() {
            screenVisible = true
            declined = false
            screenChanged?.invoke(true)
        }

        internal fun screenHidden(free: Boolean) {
            screenVisible = false
            screenChanged?.invoke(free)
        }

        /** Enters the foreground while the app is on screen, to look for the cameras once it is not. */
        internal fun prepareSearch(ctx: Context, cadence: GpsCadence) {
            if (GpsSyncState.locked) screenChanged?.invoke(true)
            val wanted = cadence to locationGranted(ctx)
            if ((screenChanged != null && prepared == wanted) || !screenVisible || declined || GpsSyncState.locked || ExportService.holdsCamera) return
            val intent = searchIntent(ctx, cadence) ?: return
            runCatching {
                ctx.startForegroundService(intent)
                prepared = wanted
            }.onFailure { FileLog.failure("GPS sync: prepare background search", it) }
        }

        private fun searchIntent(ctx: Context, cadence: GpsCadence): Intent? {
            if (!bluetoothAllowed(ctx)) return null
            val camera = searchTargets(ctx).firstOrNull() ?: return null
            return Intent(ctx, GpsService::class.java).setAction(ACTION_SEARCH)
                .putExtra(EXTRA_MAC, camera.address).putExtra(EXTRA_NAME, camera.name).putExtra(EXTRA_GPS_RATE, cadence.hertz)
        }

        private fun unattendedIntent(ctx: Context): Intent? =
            searchIntent(ctx, GpsCadence.fromStored(ctx.getSharedPreferences("open_action", Context.MODE_PRIVATE).getInt("gps_rate", 1)))
                ?.putExtra(EXTRA_UNATTENDED, true)

        /** Looks for the cameras before the app is opened. */
        internal fun searchUnattended(ctx: Context) {
            if (screenVisible || screenChanged != null || GpsSyncState.locked) return
            val intent = unattendedIntent(ctx) ?: return
            runCatching { ctx.startForegroundService(intent) }
                .onFailure { FileLog.failure("GPS sync: search without the app", it) }
        }

        /** The owner closes the app: nothing may start again. */
        internal fun closing() { declined = true }

        internal fun start(ctx: Context, camera: RemoteCameraTarget, cadence: GpsCadence): Boolean =
            startService(ctx) {
                Intent(ctx, GpsService::class.java)
                    .putExtra(EXTRA_MAC, camera.address).putExtra(EXTRA_NAME, camera.name)
                    .putExtra(EXTRA_MODEL, camera.modelId ?: 0).putExtra(EXTRA_GPS_RATE, cadence.hertz)
            }

        /**
         * Enters the foreground while the app is on screen, without a connection. Android gives no location to a
         * service that starts in the background, so a later [start] could not send any.
         */
        internal fun standBy(ctx: Context, camera: RemoteCameraTarget, cadence: GpsCadence): Boolean =
            startService(ctx) {
                Intent(ctx, GpsService::class.java).setAction(ACTION_STANDBY)
                    .putExtra(EXTRA_MAC, camera.address).putExtra(EXTRA_NAME, camera.name).putExtra(EXTRA_GPS_RATE, cadence.hertz)
            }

        /** Does nothing when the service has connected since. */
        internal fun endStandby(ctx: Context) {
            runCatching { ctx.startService(Intent(ctx, GpsService::class.java).setAction(ACTION_END_STANDBY)) }
                .onFailure { FileLog.failure("GPS sync: end standby", it) }
        }

        /** Stop the running GPS-sync service (the satellite button's job when a link is bound). */
        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, GpsService::class.java).setAction(ACTION_STOP))
        }
    }
}
