package dev.konraditurbe.osmosis.ui.main

import android.content.Context
import android.net.LinkProperties
import android.net.Network
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.ble.CameraModel
import dev.konraditurbe.osmosis.ble.GattClient
import dev.konraditurbe.osmosis.camera.CameraSession
import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.core.CameraStatus
import dev.konraditurbe.osmosis.core.MediaSession
import dev.konraditurbe.osmosis.drone.DroneSession
import dev.konraditurbe.osmosis.net.ApJoiner
import dev.konraditurbe.osmosis.net.BindFailure

internal class WifiDatalinkFlow(private val host: MainHost) {
    private var apJoiner: ApJoiner? = null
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
    private val wifiPanelLauncher = host.activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { promptWifiConsent(offload.offloadSsid, offload.offloadPass) }

    private lateinit var offload: OffloadState
    private lateinit var session: CameraSessionInfo
    private lateinit var dialogs: OffloadDialogs
    private lateinit var storage: MediaStorageResolver
    private lateinit var transfer: TransferGate
    private lateinit var hooks: LaunchHooks
    private lateinit var events: ConnectionCoordinator.Events
    private lateinit var gatt: () -> GattClient?
    private lateinit var serial: () -> Pair<ByteArray, Int>?
    private lateinit var setConnectProgress: (Int) -> Unit
    private lateinit var onCameraStatus: (CameraStatus) -> Unit
    private lateinit var publish: (MediaSession) -> Unit

    fun bind(
        offload: OffloadState,
        session: CameraSessionInfo,
        dialogs: OffloadDialogs,
        storage: MediaStorageResolver,
        transfer: TransferGate,
        hooks: LaunchHooks,
        events: ConnectionCoordinator.Events,
        gatt: () -> GattClient?,
        serial: () -> Pair<ByteArray, Int>?,
        setConnectProgress: (Int) -> Unit,
        onCameraStatus: (CameraStatus) -> Unit,
        publish: (MediaSession) -> Unit,
    ) {
        this.offload = offload
        this.session = session
        this.dialogs = dialogs
        this.storage = storage
        this.transfer = transfer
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

    fun release() { apJoiner?.release() }
    fun clearJoiner() { release(); apJoiner = null }

    fun maybeStartOffload() {
        if (!offload.offloadMode || offload.offloadTriggered) return
        offload.offloadTriggered = true
        setConnectProgress(28) // paired → waking the AP
        // The wake/AP now comes from the session sequence in onPaired() (0x00/0x2b to 0xF0, then
        // 0x53/0x10 to 0x1C). ConnectToWiFi (0x07/0x47) is NOT in Mimo's flow at all and correlated
        // with a sleeping camera terminating the link (status=19), so it's only a fallback for
        // models that never surfaced creds over BLE.
        if (offload.offloadPass.isEmpty()) {
            logLine("OFFLOAD: no BLE creds — falling back to ConnectToWiFi(0x07/47)")
            gatt()?.writeCommand(
                dev.konraditurbe.osmosis.duml.OsmoCommands.connectWifi(offload.offloadSsid, offload.offloadPass)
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
        if (hooks.noJoin) {
            logLine("OFFLOAD: --ez nojoin — skipping the WiFi join, using the current default network")
            host.main.postDelayed({ startDatalink() }, 1500)
            return
        }
        // AP needs a few seconds to come up; the WifiNetworkSpecifier dialog keeps searching
        // until it appears, so a modest delay before requesting the network is fine.
        host.main.postDelayed({ promptWifiConsent(offload.offloadSsid, offload.offloadPass) }, 3000)
    }

    /** Kick off the camera Wi-Fi join. Android's own WifiNetworkSpecifier consent popup is explanatory
     *  enough, so there's no app heads-up first — we only intervene if the *phone's* Wi-Fi is off (the
     *  join fails silently otherwise), routing the user to enable it and resuming here. */
    private fun promptWifiConsent(ssid: String, pass: String) {
        if (!host.isUiAlive) return
        val wifi = host.activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        if (wifi != null && !wifi.isWifiEnabled) { dialogs.promptEnableWifi { wifiPanelLauncher.launch(it) }; return }
        startWifiFlow(ssid, pass)
    }

    fun startWifiFlow(ssid: String, pass: String) {
        apJoiner?.release() // release any prior request so only one WiFi specifier is pending
        setConnectProgress(35) // requesting the WiFi join
        logLine("WiFi flow: ssid=\"$ssid\" passLen=${pass.length}")
        offload.datalinkStarted = false; offload.wifiRejoins = 0; offload.resumeDownloadOnRejoin = false
        offload.cameraBindFailure = null; offload.cameraUnreachable = false
        val joiner = ApJoiner(host.activity, object : ApJoiner.Listener {
            override fun onLog(s: String) = logLine(s)
            override fun onFailed(reason: String) { logLine(reason); host.main.post { onWifiJoinFailed() } }
            // Both callbacks arrive on a ConnectivityManager thread; hop to main so the download /
            // AP-loss flags stay single-threaded and the check-and-set in onDownloadClicked is safe.
            override fun onNetwork(network: Network, link: LinkProperties?, bindFailure: BindFailure?) {
                val ip4 = link?.linkAddresses?.map { it.address }
                    ?.firstOrNull { it is java.net.Inet4Address }
                // Logged because every request goes to a hardcoded 192.168.2.1: a camera network
                // whose gateway is anything else would fail the same way an unbound process does.
                val gateway = link?.routes
                    ?.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address }
                    ?.gateway?.hostAddress
                host.main.post {
                    offload.wifiUp = true
                    offload.cameraBindFailure = bindFailure
                    // A second onAvailable is a rejoin. Do NOT re-run startDatalink: it would re-fetch
                    // the whole manifest and rebuild the grid, throwing away the user's queue and
                    // scroll position mid-transfer. Downloads only need HTTP, which the rebind in
                    // onAvailable has just restored.
                    if (offload.datalinkStarted) {
                        logLine("WiFi: rejoined (ip=${ip4?.hostAddress}) — grid kept; " +
                            "list/delete/paging may need a fresh Offload")
                        events.resumeAfterRejoin()
                        return@post
                    }
                    offload.datalinkStarted = true
                    setConnectProgress(58) // WiFi joined + bound
                    logLine("WiFi link: ip=${ip4?.hostAddress} gateway=$gateway")
                    startDatalink()
                }
            }
            override fun onLost() {
                host.main.post {
                    offload.wifiUp = false
                    if (!offload.offloadMode) return@post
                    // A rejoin restores HTTP for a grid that has a live session behind it. Here nothing
                    // ever answered, so it would only bring back an AP we cannot talk to (#32).
                    if (offload.cameraUnreachable) {
                        logLine("WiFi: AP gone — not rejoining, the camera never answered over it")
                        return@post
                    }
                    // Remember to pick the transfer back up: the in-flight run is about to fail out
                    // with ENONET and its own resume loop can't help — with no network it moves zero
                    // bytes, trips the "no progress" guard, and pauses on the first attempt.
                    if (transfer.running) offload.resumeDownloadOnRejoin = true
                    if (offload.wifiRejoins >= MAX_WIFI_REJOINS) {
                        logLine("WiFi: AP gone and $MAX_WIFI_REJOINS rejoin attempts used — " +
                            "giving up, tap Offload to restart")
                        return@post
                    }
                    offload.wifiRejoins++
                    logLine("WiFi: AP gone — rejoining (attempt ${offload.wifiRejoins}/$MAX_WIFI_REJOINS)")
                    if (apJoiner?.rejoin() != true) logLine("WiFi: nothing to rejoin")
                }
            }
        })
        apJoiner = joiner
        val useWpa3 = offload.model.wpa3 && !offload.wpa3FallbackDone
        joiner.join(ssid, pass, useWpa3)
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
                    fun open(m: CameraModel): Pair<MediaSession, List<CameraFile>> {
                        logLine("=== media list [${m.name}] via udp/${m.datalinkPort} (poke=${m.tcpPoke}) ===")
                        // A drone speaks a different protocol end to end — the 0x51 session-open gate,
                        // flat DCF records instead of CompositePack, /v1 instead of /v2 (DroneSession).
                        // This is the only place in the app that decides which of the two it is.
                        val c: MediaSession =
                            if (m.isDrone) DroneSession(::logLine, m.datalinkPort, serial())
                            else CameraSession(::logLine, m.datalinkPort, m.tcpPoke)
                        c.onStatus = { s -> host.main.post { onCameraStatus(s) } }
                        c.onFetchProgress = { fp -> setConnectProgress(60 + fp * 38 / 100) } // 60→98
                        // Publish before the fetch, not after: fetchFileList owns the next 10-20 s and
                        // teardown has to be able to close this socket during it.
                        pendingSession = c
                        val f = runCatching { c.fetchFileList("192.168.2.1") }
                            .getOrElse { logLine("datalink error: ${it.message}"); emptyList() }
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
                    var (dl, files) = open(offload.model)
                    if (superseded(dl)) return@Thread
                    if (!dl.handshakeOk) {
                        val alt = offload.model.alternate()
                        logLine("datalink: nothing answered on udp/${offload.model.datalinkPort} — trying udp/${alt.datalinkPort}")
                        runCatching { dl.close() }
                        val retry = open(alt)
                        dl = retry.first; files = retry.second
                        if (dl.handshakeOk) logLine(
                            "datalink: *** ${offload.model.name} actually speaks udp/${alt.datalinkPort} " +
                                "(poke=${alt.tcpPoke}) — please report so the model table can be fixed ***"
                        )
                    }
                    if (superseded(dl)) return@Thread
                    pendingSession = null
                    publish(dl)
                    dev.konraditurbe.osmosis.net.Highlights.provider = { h -> dl.getHighlights(h) }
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
                        events.mediaListed(fixed, reached)
                        if (reached) events.autoImport(fixed, gen)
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
        setConnectProgress(0)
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
                dialogs.promptPasswordFor(addr) {
                    offload.offloadPass = dialogs.savedPassFor(addr)
                    logLine("Retrying Wi-Fi join with the updated password…")
                    startWifiFlow(offload.offloadSsid, offload.offloadPass)
                }
            }
            .setNegativeButton(R.string.back_to_cameras) { _, _ -> events.selectorRequested() }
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

    private companion object {
        /** Total AP rejoins allowed per offload session — a cap, deliberately not reset on success,
         *  so a flapping AP ends in a clear "tap Offload" rather than an endless reconnect loop. */
        private const val MAX_WIFI_REJOINS = 3
    }
}
