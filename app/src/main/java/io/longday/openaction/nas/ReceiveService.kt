package io.longday.openaction.nas

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import io.longday.openaction.R
import io.longday.openaction.camera.CameraSession
import io.longday.openaction.camera.PathAddressing
import io.longday.openaction.core.FileLog
import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.net.SizedDelivery
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.ui.ReceiveActivity
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import java.nio.file.Files
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Receives whatever the camera's automatic backup sends, until the owner turns the mode off. */
internal class ReceiveService : Service() {
    enum class Phase { OFF, CONNECTING, READY, LIMIT, STOPPING }

    data class State(
        val phase: Phase = Phase.OFF,
        val failure: NasFailure? = null,
        val waitsForRemote: Boolean = false,
        val incoming: String? = null,
        val received: Int = 0,
        val processing: String? = null,
        val processed: Int = 0,
        val withoutLocation: Int = 0,
        val unprocessed: Int = 0,
        /** Received files whose camera copy could not be deleted. */
        val kept: Int = 0,
    )

    /** Lets go of the camera's only BLE link while files arrive. Restoring the camera opens a new one. */
    private class HeldRadio(private val link: NasGatt) : NasRadio {
        private var released = false
        override val disconnected get() = released || link.disconnected
        override suspend fun <T : Any> exchange(frame: ByteArray, decode: (DjiMessage) -> T?): T = link.exchange(frame, decode)
        override fun close() {
            released = true
            link.close()
        }
    }

    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val settings by lazy { ReceiveSettings(this) }
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val wake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenAction:receive")
            .apply { setReferenceCounted(false) }
    }
    private var work: Job? = null
    private val failed = HashSet<String>()

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.receive_title), NotificationManager.IMPORTANCE_LOW),
        )
        if (work == null) {
            startForeground(ID, notification(describe(this, state.value)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            val values = settings.values
            if (!settings.enabled || !values.ready) {
                finish(null)
                return START_NOT_STICKY
            }
            current.value = State(Phase.CONNECTING)
            FileLog.warning("Receive mode is on: ${if (values.hotspot) "phone hotspot" else "local network"}, limit ${values.limitPercent}%")
            work = scope.launch { run(values) }
            scope.launch {
                state.map { describe(this@ReceiveService, it) }.distinctUntilChanged().collect {
                    if (state.value.phase != Phase.OFF) manager.notify(ID, notification(it))
                }
            }
        }
        when (intent?.action) {
            STOP -> stopReceiving()
            RETRY -> {
                synchronized(failed) { failed.clear() }
                current.update { it.copy(unprocessed = 0) }
            }
        }
        return if (settings.enabled) START_STICKY else START_NOT_STICKY
    }

    private fun notification(text: String): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, ReceiveActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.receive_title)).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(0, getString(R.string.receive_stop), stop).build()
    }

    private fun stopReceiving() {
        settings.enabled = false
        val job = work ?: return
        if (current.value.phase == Phase.STOPPING) return
        current.update { it.copy(phase = Phase.STOPPING, failure = null, incoming = null) }
        scope.launch {
            job.cancelAndJoin()
            finish(current.value.failure)
        }
    }

    private fun finish(failure: NasFailure?) {
        FileLog.warning("Receive mode is off${failure?.let { ": $it" }.orEmpty()}")
        if (wake.isHeld) wake.release()
        work = null
        current.value = State(failure = failure)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        // Android stopped the service. The camera is restored when the mode starts again.
        if (current.value.phase != Phase.OFF) current.value = State()
        holdsRadio = false
        if (wake.isHeld) wake.release()
        super.onDestroy()
    }

    private suspend fun run(values: ReceiveSettings.Values) = coroutineScope {
        withContext(Dispatchers.IO) { recover() }
        if (values.process) launch(Dispatchers.IO) { processInbox(values) }
        var pause = FIRST_RETRY_MS
        while (true) {
            current.update { it.copy(phase = Phase.CONNECTING, incoming = null) }
            val failure = try {
                if (values.hotspot) withHotspot { ssid, password, address -> session(values, ssid, password, address, null) }
                else connectivity.withNasLan(null) { network, address ->
                    session(values, values.ssid, values.password.toByteArray(), address, network)
                }
                NasFailure.NETWORK
            } catch (_: NasLinkLost) {
                NasFailure.CAMERA
            } catch (_: LanLost) {
                NasFailure.NETWORK
            } catch (e: NasWifiFailure) {
                // Fixed step names only: no network name, address or credentials.
                FileLog.warning("Receiving stopped: ${e.step}${e.code?.let { " (code $it)" }.orEmpty()}")
                e.failure
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                FileLog.warning("Receiving stopped: ${e.javaClass.simpleName}")
                NasFailure.RECEIVER
            } catch (e: SecurityException) {
                FileLog.warning("Receiving stopped: permission denied")
                NasFailure.NETWORK
            } finally {
                holdsRadio = false
            }
            // While stopping, only a camera that was not restored still matters to the owner.
            if (current.value.phase == Phase.STOPPING) {
                current.update { it.copy(failure = failure.takeIf { it == NasFailure.CLEANUP }) }
            }
            coroutineContext.ensureActive()
            if (current.value.phase in setOf(Phase.READY, Phase.LIMIT)) pause = FIRST_RETRY_MS
            current.update { it.copy(phase = Phase.CONNECTING, failure = failure, incoming = null) }
            delay(pause)
            pause = minOf(pause * 2, LAST_RETRY_MS)
        }
    }

    /** Files the camera finished just before the app died, and output that was never finished. */
    private suspend fun recover() {
        for (uri in settings.unfinished) SizedDelivery.discard(contentResolver, uri.toUri())
        settings.unfinished = emptySet()
        partsDir().listFiles()?.forEach { it.delete() }
        for (inbox in NasReceiver.abandoned(this)) {
            try {
                val files = IncomingFiles(inbox.toPath())
                files.scan()
                for (file in files.scan()) if (file.complete) accept(file)
                NasReceiver.removeInbox(inbox)
            } catch (e: IOException) {
                FileLog.warning("Cannot recover received files: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun partsDir() = File(noBackupFilesDir, "receive-parts").apply { mkdirs() }

    /** Android does not name the hotspot's interface, so its address is the one that appears. */
    @SuppressLint("MissingPermission") // Checked before the mode starts. A later refusal is reported by run().
    private suspend fun withHotspot(use: suspend (String, ByteArray, Inet4Address) -> Unit) = coroutineScope {
        fun candidates() = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
        val before = candidates()
        val ready = CompletableDeferred<WifiManager.LocalOnlyHotspotReservation>()
        var held: WifiManager.LocalOnlyHotspotReservation? = null
        var closed = false
        getSystemService(WifiManager::class.java).startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) {
                if (closed) reservation.close() else {
                    held = reservation
                    ready.complete(reservation)
                }
            }

            override fun onStopped() = cancel(LanLost())

            override fun onFailed(reason: Int) {
                ready.completeExceptionally(NasWifiFailure("hotspot", reason, NasFailure.NETWORK))
            }
        }, Handler(Looper.getMainLooper()))
        try {
            val reservation = withTimeoutOrNull(30_000) { ready.await() }
                ?: throw NasWifiFailure("hotspot timeout", failure = NasFailure.NETWORK)
            // Android chooses both, and may change them every time.
            @Suppress("DEPRECATION")
            val account = if (Build.VERSION.SDK_INT >= 30) {
                reservation.softApConfiguration.let { it.ssid to it.passphrase }
            } else reservation.wifiConfiguration.let { it?.SSID to it?.preSharedKey }
            val ssid = account.first ?: throw NasWifiFailure("hotspot name", failure = NasFailure.NETWORK)
            val password = account.second ?: throw NasWifiFailure("hotspot password", failure = NasFailure.NETWORK)
            fun added() = candidates().singleOrNull { it !in before }
            withTimeoutOrNull(10_000) { while (added() == null) delay(250) }
            val address = added() ?: throw NasWifiFailure("hotspot address", failure = NasFailure.NETWORK)
            use(ssid, password.toByteArray(), address)
        } finally {
            closed = true
            held?.close()
        }
    }

    private suspend fun session(
        values: ReceiveSettings.Values, ssid: String, password: ByteArray, address: Inet4Address, network: Network?,
    ) {
        // The camera has one Bluetooth link. Remote was there first.
        while (GpsSyncState.locked) {
            current.update { it.copy(waitsForRemote = true) }
            delay(1000)
        }
        current.update { it.copy(waitsForRemote = false) }
        holdsRadio = true
        val device = getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(values.camera)
        var radio: HeldRadio? = null
        val lan = NasCameraLan(connect = { lost ->
            if (GpsSyncState.locked) throw NasWifiFailure("Remote is connected")
            holdsRadio = true
            HeldRadio(NasGatt.open(this, device, lost)).also { if (radio == null) radio = it }
        })
        lan.use({ found ->
            val entry = found.firstOrNull { it.ssid.contentEquals(ssid.toByteArray()) }
                ?: throw NasWifiFailure("network not found", failure = NasFailure.SCAN)
            NasSelection(entry, password)
        }) { submission ->
            val receiver = withContext(Dispatchers.IO) { NasReceiver.start(this@ReceiveService, address) }
            try {
                withTimeoutOrNull(60_000) { submission.configure(receiver.destination) } ?: throw NasWifiFailure("NAS setup timeout")
                radio?.close()
                holdsRadio = false
                current.update { it.copy(phase = Phase.READY, failure = null) }
                FileLog.warning("Ready to receive, automatic backup is on")
                withContext(Dispatchers.IO) { collect(values, receiver, network) }
            } finally {
                holdsRadio = true
                withContext(NonCancellable + Dispatchers.IO) {
                    receiver.pause()
                    try {
                        // The camera counts these as sent and will not offer them again.
                        val files = IncomingFiles(receiver.inbox.toPath())
                        files.scan()
                        for (file in files.scan()) if (file.complete) accept(file)
                        receiver.close()
                    } catch (e: IOException) {
                        // Files stay in private storage. The next start tries again.
                        FileLog.warning("Received files are not saved yet: ${e.javaClass.simpleName}")
                    }
                }
            }
        }
    }

    private suspend fun collect(values: ReceiveSettings.Values, receiver: NasReceiver, network: Network?) {
        val files = IncomingFiles(receiver.inbox.toPath())
        val limit = StorageLimit(noBackupFilesDir.totalSpace, values.limitPercent)
        val lengths = HashMap<String, Long>()
        val waiting = ArrayList<CameraCopy>()
        var blocked: Long? = null
        var quiet = 0
        var retryAt = 0L
        while (true) {
            coroutineContext.ensureActive()
            if (blocked == null && !receiver.running) throw NasWifiFailure("receiver stopped", failure = NasFailure.RECEIVER)
            val found = files.scan()
            val (complete, partial) = found.partition { it.complete }
            if (found.isNotEmpty()) wake.acquire(WAKE_MS)
            else if (current.value.processing == null && wake.isHeld) wake.release()
            if (complete.isNotEmpty() && System.nanoTime() >= retryAt) {
                try {
                    for (file in complete) accept(file)?.let { if (values.deleteFromCamera) waiting += it }
                    current.update { if (it.failure == NasFailure.STORAGE) it.copy(failure = null) else it }
                } catch (e: IOException) {
                    FileLog.warning("Cannot save a received file: ${e.javaClass.simpleName}")
                    retryAt = System.nanoTime() + 30_000_000_000L
                    current.update { it.copy(failure = NasFailure.STORAGE) }
                }
            }
            for (file in partial) lengths.getOrPut(file.remote) { cameraLength(receiver.peer, network, file.remote) ?: 0 }
            current.update { it.copy(incoming = partial.firstOrNull { file -> file.original }?.name) }

            val usable = noBackupFilesDir.usableSpace
            val stopped = blocked
            if (stopped == null) {
                val sizes = partial.map { it.bytes to maxOf(it.bytes, lengths.getValue(it.remote)) }
                if (!limit.allows(usable, StorageLimit.needed(sizes, values.process))) {
                    receiver.pause()
                    for (file in partial) Files.deleteIfExists(file.path)
                    blocked = StorageLimit.needed(sizes.map { 0L to it.second }, values.process)
                    current.update { it.copy(phase = Phase.LIMIT, incoming = null) }
                    FileLog.warning("Storage limit reached, receiving is paused")
                }
            } else if (limit.allows(usable, stopped)) {
                receiver.resume()
                blocked = null
                current.update { it.copy(phase = Phase.READY) }
                FileLog.warning("Space is available again, receiving continues")
            }

            quiet = if (partial.isEmpty()) quiet + 1 else 0
            if (waiting.isNotEmpty() && quiet >= QUIET_SCANS) {
                deleteFromCamera(receiver.peer, network, waiting)
                waiting.clear()
            }
            delay(1000)
        }
    }

    private fun cameraHttp(host: String, network: Network?) =
        CameraHttp(host) { network?.socketFactory?.createSocket() ?: Socket() }

    private fun cameraLength(peer: String?, network: Network?, remote: String): Long? = peer?.let { host ->
        (0..1).firstNotNullOfOrNull { store ->
            try {
                cameraHttp(host, network).length(PathAddressing.byPath(store, remote))
            } catch (_: IOException) {
                null
            }
        }
    }

    /** Publishes one complete file and removes it from staging. Returns what may be deleted from the camera. */
    private suspend fun accept(file: Incoming): CameraCopy? {
        val context = coroutineContext
        if (!file.original) {
            Files.deleteIfExists(file.path)
            return null
        }
        val copy = CameraCopy.of(file.path, file.remote, file.bytes)
        val known = settings.digest(file.remote, file.bytes)
        val saved = copy.saveUnlessKnown(known, { Inbox.digest(file.path, context::ensureActive) }) {
            val digest = try {
                Inbox.publish(this, file.path, file.name, file.bytes, context::ensureActive)
            } catch (e: RuntimeException) {
                if (e is CancellationException) throw e
                throw IOException("Media storage is unavailable", e)
            }
            settings.remember(file.remote, file.bytes, digest)
            current.update { it.copy(received = it.received + 1) }
            FileLog.warning("Received a complete file, ${file.bytes / 1_000_000} MB")
        }
        if (saved == null) FileLog.warning("The camera sent a file that was already received")
        Files.deleteIfExists(file.path)
        return saved
    }

    private suspend fun deleteFromCamera(peer: String?, network: Network?, copies: List<CameraCopy>) {
        val context = coroutineContext
        val deleted = if (peer == null) emptyList() else {
            val session = CameraSession({ })
            try {
                CameraCleanup(session, cameraHttp(peer, network)).delete(peer, copies, context::ensureActive)
            } catch (e: IOException) {
                FileLog.warning("Cannot check the camera's files: ${e.javaClass.simpleName}")
                emptyList()
            } finally {
                session.close()
            }
        }
        FileLog.warning("Deleted ${deleted.size} of ${copies.size} received files from the camera")
        current.update { it.copy(kept = it.kept + copies.size - deleted.size) }
    }

    private suspend fun processInbox(values: ReceiveSettings.Values) {
        val context = coroutineContext
        val folder = checkNotNull(values.folder)
        while (true) {
            val next = Inbox.items(this).firstOrNull { synchronized(failed) { it.uri.toString() !in failed } }
            if (next == null) {
                delay(3000)
                continue
            }
            wake.acquire(WAKE_MS)
            current.update { it.copy(processing = next.name) }
            try {
                val result = SizedDelivery.deliver(contentResolver, next.uri, next.name, next.video, folder, partsDir(),
                    values.partBytes, { settings.unfinished += it.toString() }) {
                    context.ensureActive()
                    wake.acquire(WAKE_MS)
                }
                settings.unfinished = emptySet()
                if (contentResolver.delete(next.uri, null, null) == 0) throw IOException("Cannot delete the original")
                current.update { it.copy(processed = it.processed + 1, withoutLocation = it.withoutLocation + if (result.withoutLocation > 0) 1 else 0) }
                FileLog.warning("Processed a file into ${result.parts} part(s), ${result.withoutLocation} without location")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Media codecs and storage providers fail with many unchecked types. The original stays.
                FileLog.warning("Cannot process a file: ${e.javaClass.simpleName}")
                synchronized(failed) { failed += next.uri.toString() }
                settings.unfinished = emptySet()
                current.update { it.copy(unprocessed = it.unprocessed + 1) }
            } finally {
                current.update { it.copy(processing = null) }
            }
        }
    }

    companion object {
        private const val CHANNEL = "camera_receive"
        private const val ID = 43
        private const val STOP = "io.longday.openaction.STOP_RECEIVE"
        private const val RETRY = "io.longday.openaction.RETRY_RECEIVE"
        private const val FIRST_RETRY_MS = 5000L
        private const val LAST_RETRY_MS = 60_000L
        private const val WAKE_MS = 10 * 60_000L
        private const val QUIET_SCANS = 5

        private val current = MutableStateFlow(State())
        val state: StateFlow<State> = current

        /** The mode owns the camera's Wi-Fi, so Files and streaming have to wait. */
        val active get() = current.value.phase != Phase.OFF

        /** Remote can use Bluetooth again as soon as the camera is set up. */
        @Volatile var holdsRadio = false
            private set

        fun start(context: Context) {
            ReceiveSettings(context).enabled = true
            context.startForegroundService(Intent(context, ReceiveService::class.java))
            // Before the service runs, so that Remote does not reconnect automatically first.
            if (!active) current.value = State(Phase.CONNECTING)
        }

        /** Android may have stopped the app while the mode was on. */
        fun resume(context: Context) {
            if (!active && ReceiveSettings(context).enabled) start(context)
        }

        fun stop(context: Context) = send(context, STOP)
        fun retry(context: Context) = send(context, RETRY)

        private fun send(context: Context, action: String) {
            if (active) context.startForegroundService(Intent(context, ReceiveService::class.java).setAction(action))
        }

        fun describe(context: Context, state: State): String = buildList {
            add(context.getString(when (state.phase) {
                Phase.OFF -> R.string.receive_off
                Phase.CONNECTING -> R.string.receive_connecting
                Phase.READY -> R.string.receive_ready
                Phase.LIMIT -> R.string.receive_limit_reached
                Phase.STOPPING -> R.string.receive_stopping
            }))
            if (state.waitsForRemote) add(context.getString(R.string.receive_remote_first))
            state.failure?.let {
                add(context.getString(when (it) {
                    NasFailure.NETWORK -> R.string.nas_fail_network
                    NasFailure.RECEIVER -> R.string.nas_fail_receiver
                    NasFailure.STORAGE -> R.string.nas_fail_storage
                    NasFailure.CAMERA -> R.string.nas_fail_camera
                    NasFailure.SCAN -> R.string.nas_fail_scan
                    NasFailure.JOIN -> R.string.nas_fail_join
                    NasFailure.CLEANUP -> R.string.nas_fail_cleanup
                }))
            }
            state.incoming?.let { add(context.getString(R.string.receive_incoming, it)) }
            state.processing?.let { add(context.getString(R.string.receive_processing, it)) }
            if (state.received > 0) add(context.getString(R.string.receive_received, state.received))
            if (state.processed > 0) add(context.getString(R.string.receive_processed, state.processed))
            if (state.withoutLocation > 0) add(context.getString(R.string.receive_without_location, state.withoutLocation))
            if (state.unprocessed > 0) add(context.getString(R.string.receive_unprocessed, state.unprocessed))
            if (state.kept > 0) add(context.getString(R.string.receive_kept, state.kept))
        }.joinToString("\n")
    }
}
