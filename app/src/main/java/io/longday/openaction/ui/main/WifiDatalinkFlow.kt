package io.longday.openaction.ui.main

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.LinkProperties
import android.net.Network
import android.net.wifi.WifiManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import io.longday.openaction.R
import io.longday.openaction.ble.Brand
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.ble.GattClient
import io.longday.openaction.camera.CameraSession
import io.longday.openaction.camera.IncompleteListing
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.CameraStatus
import io.longday.openaction.core.FileStep
import io.longday.openaction.core.MediaSession
import io.longday.openaction.drone.DroneSession
import io.longday.openaction.net.ApJoiner
import io.longday.openaction.net.BindFailure

internal class WifiDatalinkFlow(private val host: MainHost) {
    private var apJoiner: ApJoiner? = null
    private var radioReceiver: BroadcastReceiver? = null
    private val radioToken = Any()
    /**
     * Generation stamp for the datalink worker, bumped on every start and every teardown.
     *
     * [startDatalink] does its work on a thread, and the slow part — `fetchFileList`, 10-20 s — runs
     * before the session is ever assigned to [datalink]. So a reconnect during that window could not
     * see the session in flight, could not close it, and simply started a second one: two
     * `CameraSession`s on udp/9004 against a camera that has exactly one session. Caught on a Pocket 3
     * where connect #4 began 0.4 s *before* connect #3 reported its result, and the two failed
     * attempts got zero `0x00/0x27` frames while the camera pushed 1000+ of everything else — the
     * query was reaching a camera whose session we had already replaced underneath it.
     *
     * A worker compares this on completion and drops its result if it has been superseded. Atomic
     * because it is touched from the main thread and the ConnectivityManager callback.
     */
    private val datalinkGen = java.util.concurrent.atomic.AtomicInteger(0)

    /** The session a worker is building. Published *before* the fetch so teardown can close it. */
    @Volatile private var pendingSession: MediaSession? = null

    // Returning from the Wi-Fi settings panel: re-check and continue the camera Wi-Fi join.
    private var panelOwner: CameraNetwork? = null
    private val wifiPanelLauncher = host.activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (panelOwner === offload.network) promptWifiConsent(offload.offloadSsid, offload.offloadPass)
    }

    private lateinit var offload: OffloadState
    private lateinit var session: CameraSessionInfo
    private lateinit var dialogs: OffloadDialogs
    private lateinit var storage: MediaStorageResolver
    private lateinit var hooks: LaunchHooks
    private lateinit var events: ConnectionCoordinator.Events
    private lateinit var gatt: () -> GattClient?
    private lateinit var serial: () -> Pair<ByteArray, Int>?
    private lateinit var setConnectProgress: (FileStep?) -> Unit
    private lateinit var onCameraStatus: (CameraStatus) -> Unit
    private lateinit var publish: (MediaSession) -> Unit

    fun bind(
        offload: OffloadState,
        session: CameraSessionInfo,
        dialogs: OffloadDialogs,
        storage: MediaStorageResolver,
        hooks: LaunchHooks,
        events: ConnectionCoordinator.Events,
        gatt: () -> GattClient?,
        serial: () -> Pair<ByteArray, Int>?,
        setConnectProgress: (FileStep?) -> Unit,
        onCameraStatus: (CameraStatus) -> Unit,
        publish: (MediaSession) -> Unit,
    ) {
        this.offload = offload
        this.session = session
        this.dialogs = dialogs
        this.storage = storage
        this.hooks = hooks
        this.events = events
        this.gatt = gatt
        this.serial = serial
        this.setConnectProgress = setConnectProgress
        this.onCameraStatus = onCameraStatus
        this.publish = publish
    }

    val joinerHeld get() = apJoiner != null
    val sessionInFlight get() = pendingSession != null
    fun generationCurrent(generation: Int) = generation == datalinkGen.get()
    fun invalidate() { datalinkGen.incrementAndGet() }

    fun closePending() {
        // Supersede any datalink worker still running, and close the session it is mid-fetch on.
        // Bumping the generation alone is not enough — that only stops it *publishing* its result,
        // while its socket would keep holding udp/9004 against a camera the next connect is about to
        // handshake with. Closing it here is what actually frees the port.
        datalinkGen.incrementAndGet()
        runCatching { pendingSession?.close() }; pendingSession = null
    }

    fun release() {
        cancelRadioWait()
        panelOwner = null
        offload.network.close()
        apJoiner?.release()
        apJoiner = null
        events.networkChanged()
    }

    fun maybeStartOffload() {
        if (!offload.offloadMode || offload.offloadTriggered) return
        offload.offloadTriggered = true
        setConnectProgress(FileStep.ACCESS_POINT)
        // The wake/AP now comes from the session sequence in onPaired() (0x00/0x2b to 0xF0, then
        // 0x53/0x10 to 0x1C). ConnectToWiFi (0x07/0x47) is NOT in Mimo's flow at all and correlated
        // with a sleeping camera terminating the link (status=19), so it's only a fallback for
        // models that never surfaced creds over BLE.
        if (offload.offloadPass.isEmpty()) {
            logLine("OFFLOAD: no BLE creds — falling back to ConnectToWiFi(0x07/47)")
            gatt()?.writeCommand(
                io.longday.openaction.duml.OsmoCommands.connectWifi(offload.offloadSsid, offload.offloadPass)
            )
        } else {
            logLine("OFFLOAD: paired -> AP up via the session sequence (0x00/0x2b + 0x53/0x10)")
        }
        // DEBUG (`--ez nojoin true`): assume the phone is ALREADY on the camera/drone AP via Android's
        // own WiFi settings, and skip WifiNetworkSpecifier + bindProcessToNetwork entirely.
        //
        // This exists to make the session capturable. PCAPdroid captures through a VPN interface, but
        // bindProcessToNetwork pins our sockets to the AP network and bypasses that VPN — so a VPN-mode
        // capture sees none of our traffic (and on this tablet the bind then fails outright, killing the
        // datalink). Joining the AP normally makes it the DEFAULT route, so our traffic goes through the
        // VPN, gets captured, and still reaches the drone.
        val owner = offload.network
        if (hooks.noJoin) {
            logLine("OFFLOAD: --ez nojoin — skipping the WiFi join, using the current default network")
            host.main.postDelayed({
                if (owner === offload.network && offload.offloadMode && host.isUiAlive) {
                    setConnectProgress(FileStep.CHANNEL)
                    startDatalink()
                }
            }, 1500)
            return
        }
        // AP needs a few seconds to come up; the WifiNetworkSpecifier dialog keeps searching
        // until it appears, so a modest delay before requesting the network is fine.
        host.main.postDelayed({
            if (owner === offload.network && offload.offloadMode) promptWifiConsent(offload.offloadSsid, offload.offloadPass)
        }, 3000)
    }

    /** Kick off the camera Wi-Fi join. Android's own WifiNetworkSpecifier consent popup is explanatory
     *  enough, so there's no app heads-up first — we only intervene if the *phone's* Wi-Fi is off (the
     *  join fails silently otherwise), routing the user to enable it and resuming here. */
    private fun promptWifiConsent(ssid: String, pass: String) {
        if (!host.isUiAlive) return
        val wifi = host.activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        if (wifi != null && !wifi.isWifiEnabled) {
            val owner = offload.network
            dialogs.promptEnableWifi {
                if (owner === offload.network) {
                    panelOwner = owner
                    wifiPanelLauncher.launch(it)
                }
            }
            return
        }
        startWifiFlow(ssid, pass)
    }

    fun startWifiFlow(ssid: String, pass: String) {
        if (!host.isUiAlive) return
        release()
        offload.clearNetwork()
        offload.offloadSsid = ssid
        offload.offloadPass = pass
        offload.datalinkStarted = false
        offload.cameraBindFailure = null
        offload.cameraUnreachable = false
        setConnectProgress(FileStep.WIFI)
        join(offload.network.begin())
    }

    fun retryNetwork() {
        if (!host.isUiAlive) return
        offload.network.retry()?.let { rejoin(it) }
    }

    private fun cancelRadioWait() {
        host.main.removeCallbacksAndMessages(radioToken)
        radioReceiver?.let { host.activity.unregisterReceiver(it) }
        radioReceiver = null
    }

    private val action6Gallery: Boolean
        get() = offload.brand == Brand.DJI && offload.modelId == 0x0018 && session.datalink() is CameraSession

    private fun detachForRecovery() {
        cancelRadioWait()
        apJoiner?.release()
        apJoiner = null
        events.networkChanged()
    }

    fun beginBleRecovery(): CameraNetwork.Request? {
        if (!action6Gallery) return null
        val request = offload.network.bleLost() ?: return null
        detachForRecovery()
        return request
    }

    fun bleRestored(request: CameraNetwork.Request) {
        if (offload.network.bleRestored(request)) rejoin(request)
    }

    private fun rejoin(request: CameraNetwork.Request) {
        val camera = offload.network
        detachForRecovery()
        val wifi = host.activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        fun whenEnabled(enabled: Boolean) {
            if (!host.isUiAlive || !camera.radioReady(request, enabled)) return
            cancelRadioWait()
            if (!action6Gallery) {
                join(request)
                return
            }
            // The camera may have withdrawn its AP while the phone radio was off.
            gatt()?.writeCommand(io.longday.openaction.duml.OsmoCommands.session5310())
            host.main.postDelayed({
                if (host.isUiAlive && camera.request === request) join(request)
            }, radioToken, 3000)
        }
        if (wifi.isWifiEnabled) {
            whenEnabled(true)
            return
        }
        logLine("WiFi: waiting for phone radio")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = whenEnabled(wifi.isWifiEnabled)
        }
        ContextCompat.registerReceiver(host.activity, receiver, IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        radioReceiver = receiver
        host.main.postDelayed({
            if (camera.radioTimeout(request)) {
                cancelRadioWait()
                logLine("WiFi: phone radio still off")
                events.networkChanged()
            }
        }, radioToken, 30_000)
        // Also sample after registration: an enable broadcast can race onLost.
        whenEnabled(wifi.isWifiEnabled)
    }

    private fun join(request: CameraNetwork.Request) {
        val camera = offload.network
        events.networkChanged()
        val joiner = ApJoiner(host.activity, object : ApJoiner.Listener {
            override fun onLog(s: String) = logLine(s)

            override fun onFailed(reason: String) {
                if (!camera.failed(request)) return
                logLine(reason)
                events.networkChanged()
                // A failed rejoin must not fall through to the initial password/WPA fallback,
                // which would start a fresh manifest and discard the queue.
                if (!offload.datalinkStarted) onWifiJoinFailed()
            }

            override fun onNetwork(network: Network, link: LinkProperties?, bindFailure: BindFailure?) {
                if (bindFailure != null) {
                    if (!camera.failed(request)) return
                    offload.cameraBindFailure = bindFailure
                    apJoiner?.release()
                    events.networkChanged()
                    if (!offload.datalinkStarted) {
                        setConnectProgress(null)
                        reportUnreachable()
                    }
                    return
                }
                val existing = session.datalink()
                if (request.radioReady && action6Gallery && existing is CameraSession) {
                    Thread {
                        val ready = existing.restoreLink { camera.request === request }
                        host.main.post {
                            if (camera.request !== request || !host.isUiAlive) return@post
                            if (ready && camera.bound(request)) {
                                existing.startKeepAlive()
                                offload.cameraBindFailure = null
                                logLine("WiFi: camera datalink restored; keeping gallery")
                            } else if (camera.failed(request)) {
                                apJoiner?.release()
                                logLine("WiFi: camera datalink unavailable after rejoin")
                            }
                            events.networkChanged()
                        }
                    }.start()
                    return
                }
                if (!camera.bound(request)) return
                offload.cameraBindFailure = null
                events.networkChanged()
                if (offload.datalinkStarted) {
                    logLine("WiFi: rebound camera network; keeping gallery")
                    return
                }
                offload.datalinkStarted = true
                setConnectProgress(FileStep.CHANNEL)
                startDatalink()
            }

            override fun onLost() {
                if (camera.request !== request) return
                val next = camera.lost(request)
                if (next != null && !offload.cameraUnreachable && host.isUiAlive) {
                    logLine("WiFi: camera network lost; requesting rejoin")
                    rejoin(next)
                } else {
                    if (next != null) camera.failed(next)
                    logLine("WiFi: camera network lost; automatic recovery stopped")
                    events.networkChanged()
                }
            }
        })
        apJoiner = joiner
        try {
            joiner.join(offload.offloadSsid, offload.offloadPass,
                wpa3 = offload.model.wpa3 && !offload.wpa3FallbackDone,
                rejoining = offload.datalinkStarted)
        } catch (_: SecurityException) {
            if (!camera.failed(request)) return
            joiner.release()
            setConnectProgress(null)
            events.networkChanged()
            host.toast(host.activity.getString(R.string.download_reason_permission_denied, host.activity.getString(R.string.download)))
        }
    }

    /** Open the datalink and fetch the media list. Split out of the join callback so the `nojoin`
     *  debug path can run it against whatever network is already current. */
    private fun startDatalink() {
                val gen = datalinkGen.incrementAndGet()
                Thread {
                    // Datalink port + poke come from the model AND brand: 10004/no-poke was only ever
                    // confirmed on the Xtra rebrand (own OUI EC:9E:EA), so a genuine DJI unit gets the
                    // DJI-standard 9004+poke. Either guess can be wrong on an untested model, so if the
                    // handshake never lands we retry the alternate config and log which port answered.
                    var incomplete = false
                    fun open(m: CameraModel): Pair<MediaSession, List<CameraFile>> {
                        incomplete = false
                        logLine("=== media list [${m.name}] via udp/${m.datalinkPort} (poke=${m.tcpPoke}) ===")
                        // A drone speaks a different protocol end to end — the 0x51 session-open gate,
                        // flat DCF records instead of CompositePack, /v1 instead of /v2 (DroneSession).
                        // This is the only place in the app that decides which of the two it is.
                        val c: MediaSession =
                            if (m.isDrone) DroneSession(::logLine, m.datalinkPort, serial())
                            else CameraSession(::logLine, m.datalinkPort, m.tcpPoke)
                        c.onStatus = { s -> host.main.post { if (generationCurrent(gen)) onCameraStatus(s) } }
                        c.onFetchProgress = { fp ->
                            // Camera and drone both report 50 after registration, before listing.
                            if (fp == 50) host.main.post {
                                if (generationCurrent(gen)) setConnectProgress(FileStep.FILES)
                            }
                        }
                        // Publish before the fetch, not after: fetchFileList owns the next 10-20 s and
                        // teardown has to be able to close this socket during it.
                        pendingSession = c
                        val f = runCatching { c.fetchFileList("192.168.2.1") }
                            .getOrElse {
                                incomplete = it is IncompleteListing
                                logLine("datalink error: ${it.message}")
                                emptyList()
                            }
                        return c to f
                    }

                    /** Abandon this worker's session if a newer connect has replaced it. */
                    fun superseded(dl: MediaSession): Boolean {
                        if (gen == datalinkGen.get()) return false
                        logLine("datalink: this connect was superseded by a newer one — dropping its session")
                        runCatching { dl.close() }
                        return true
                    }

                    session.datalink()?.close()
                    var model = offload.model
                    var (dl, files) = open(model)
                    if (superseded(dl)) return@Thread
                    if (!dl.handshakeOk) {
                        val alt = offload.model.alternate()
                        logLine("datalink: nothing answered on udp/${offload.model.datalinkPort} — trying udp/${alt.datalinkPort}")
                        runCatching { dl.close() }
                        model = alt
                        val retry = open(model)
                        dl = retry.first; files = retry.second
                        if (dl.handshakeOk) logLine(
                            "datalink: *** ${offload.model.name} actually speaks udp/${alt.datalinkPort} " +
                                "(poke=${alt.tcpPoke}) — please report so the model table can be fixed ***"
                        )
                    }
                    if (superseded(dl)) return@Thread
                    if (incomplete) {
                        dl.close()
                        if (!generationCurrent(gen)) return@Thread
                        logLine("datalink: requesting the missing list once in a fresh session")
                        val retry = open(model)
                        dl = retry.first
                        files = retry.second
                        if (superseded(dl)) return@Thread
                        if (incomplete || !dl.handshakeOk) {
                            dl.close()
                            pendingSession = null
                            host.main.post {
                                if (!generationCurrent(gen) || !host.isUiAlive) return@post
                                setConnectProgress(null)
                                events.selectorRequested()
                                host.toast(host.activity.getString(R.string.files_list_failed))
                            }
                            return@Thread
                        }
                    }
                    pendingSession = null
                    publish(dl)
                    io.longday.openaction.net.Highlights.provider = { h -> dl.getHighlights(h) }
                    // Whenever the camera answered: it holds the AP up, polls status for the pill, and
                    // holds playback (#12). Gating on files.isNotEmpty() left an empty camera (e.g. an
                    // Action 6 with no media) with a dead pill — status is only parsed in this loop.
                    // Not when nothing answered: the socket is already closed, and the loop's playback
                    // entry would log a camera "not answering" commands it never received (#32).
                    val reached = dl.handshakeOk
                    if (reached) dl.startKeepAlive()
                    // Storage (/v2 mount) is resolved per file from its handle's store bit (internal
                    // 0x40000000 → storage 1, else 0), confirmed by one HEAD per store. See resolveStorage.
                    storage.reset()
                    val fixed = storage.applyStorageAndSort(files)
                    logLine("MANIFEST: ${fixed.size} files — " +
                        fixed.groupBy { it.storage }.entries.sortedBy { it.key }
                            .joinToString(", ") { (s, list) -> "storage=$s (${list.size} files)" } +
                        (if (dl.moreAvailable) " · more on scroll" else ""))
                    host.main.post {
                        if (gen != datalinkGen.get()) return@post
                        // Debug-only nojoin bypasses the network request; require the camera handshake.
                        if (hooks.noJoin && reached && apJoiner == null) offload.network.bound(offload.network.begin())
                        events.mediaListed(fixed, reached)
                    }
                }.start()
    }

    /**
     * WiFi join failed (WifiNetworkSpecifier `onUnavailable` — wrong password, AP down, or the user
     * dismissed the system dialog; Android can't tell them apart). If we joined with a *saved*
     * password, the usual cause is a stale one — the camera was factory-reset and regenerated it — so
     * offer to re-enter it and retry, instead of silently stranding the saved camera. The AP is still
     * up from the ConnectToWiFi we just sent, so retrying the join alone (no re-pair) works once the
     * password is right. First-time cameras (no saved password) already prompt up front, so there's
     * nothing stale to fix — just leave the user on the selector.
     */
    private fun onWifiJoinFailed() {
        if (!host.isUiAlive) return
        // A WPA3 AP (the 360) that won't SAE-join on this phone: retry the same join as WPA2 once,
        // silently, before falling through to the password dialog. If the 360 is actually WPA2 this
        // also self-corrects the model table's guess.
        if (offload.model.wpa3 && !offload.wpa3FallbackDone) {
            offload.wpa3FallbackDone = true
            logLine("WiFi: WPA3 join failed — retrying \"${offload.offloadSsid}\" as WPA2")
            startWifiFlow(offload.offloadSsid, offload.offloadPass)
            return
        }
        setConnectProgress(null)
        val owner = offload.network
        val addr = offload.address ?: return
        if (dialogs.savedPassFor(addr).isEmpty()) return
        // If we already tried BOTH securities (WPA3 then the WPA2 fallback) and still failed, the
        // password is almost certainly fine — it's the phone not joining this AP's Wi-Fi security.
        // Don't send the user chasing a password that isn't the problem (as the 360 did before).
        val bothSecuritiesTried = offload.model.wpa3 && offload.wpa3FallbackDone
        val message = if (bothSecuritiesTried) host.activity.getString(R.string.wifi_join_failed_wpa_message, offload.offloadSsid)
        else host.activity.getString(R.string.wifi_join_failed_message)
        AlertDialog.Builder(host.activity)
            .setTitle(host.activity.getString(R.string.couldnt_join_wifi, offload.offloadSsid))
            .setMessage(message)
            .setPositiveButton(R.string.reenter_password) { _, _ ->
                if (owner !== offload.network) return@setPositiveButton
                dialogs.promptPasswordFor(addr) {
                    if (owner !== offload.network) return@promptPasswordFor
                    offload.offloadPass = dialogs.savedPassFor(addr)
                    logLine("Retrying Wi-Fi join with the updated password…")
                    startWifiFlow(offload.offloadSsid, offload.offloadPass)
                }
            }
            .setNegativeButton(R.string.back_to_cameras) { _, _ ->
                if (owner === offload.network) events.selectorRequested()
            }
            .setCancelable(false)
            .show()
    }

    /**
     * The phone joined the camera's Wi-Fi, but nothing answered the datalink on either port. Says so,
     * instead of reporting an empty camera. When Android also refused to bind us to that network, that
     * refusal is the cause (#32), and it is the user's to fix: a VPN, ad blocker or firewall app.
     */
    fun reportUnreachable() {
        offload.cameraUnreachable = true
        if (!host.isUiAlive) return
        val bind = offload.cameraBindFailure
        if (bind == null) {
            logLine("No media listed: the camera never answered over Wi-Fi, so this says nothing about its card.")
            host.toast(host.activity.getString(R.string.camera_unreachable, session.pillName()))
            return
        }
        logLine("No media listed: nothing reached the camera, because Android would not route this app " +
            "over its network (${bind.describe()}).")
        AlertDialog.Builder(host.activity)
            .setTitle(R.string.camera_network_blocked_title)
            .setMessage(host.activity.getString(R.string.camera_network_blocked_message, offload.offloadSsid))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

}
