package io.longday.openaction.ui.main

import io.longday.openaction.cameraPrefs
import androidx.core.content.edit
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.ble.GattClient
import io.longday.openaction.core.FileStep
import io.longday.openaction.drone.DronePairing
import io.longday.openaction.duml.DjiMessage

internal class BlePairingFlow(
    private val host: MainHost,
    private val offload: OffloadState,
    private val dialogs: OffloadDialogs,
    private val wifi: WifiDatalinkFlow,
    private val nav: MainNavigation,
    private val currentGatt: () -> GattClient?,
    private val setConnectProgress: (FileStep?) -> Unit,
    private val linkLost: () -> Unit,
    private val setupFailed: () -> Unit,
    private val pinOverride: String?,
) : GattClient.Listener {
    // Pairing PIN string sent in SetPairingPIN — an app-chosen token (any value pairs; the camera
    // shows its approval popup once, then stores it for silent re-pair). Overridable via
    // `am start ... --es pin <value>`.
    private var pairPin = pinOverride ?: "osmo"

    /** Serial + tag read off the drone's identity beacon over BLE, handed to the datalink session. */
    var bleDroneSerial: Pair<ByteArray, Int>? = null
        private set

    fun selectToken(model: CameraModel) {
        pairPin = pinOverride ?: model.pairingToken
        bleDroneSerial = null
        typeCounts.clear()
    }

    // Teardown removes every delayed write and fallback belonging to this client.
    private fun postDelayed(action: () -> Unit, delay: Long) {
        val owner = currentGatt() ?: return
        host.main.postDelayed(action, owner, delay)
    }

    // Telemetry flood control: log each distinct DUML (flags/set/cmd) once, then every 25th.
    private val typeCounts = HashMap<Int, Int>()

    // BLE keepalive: the Nano drops an idle paired link after ~5-6s, so we ping it ~1 Hz.
    private var keepaliveOn = false
    private val keepalive = object : Runnable {
        override fun run() {
            // Mimo keeps the paired link alive with 0x00/0x2b `01 01` roughly every 0.5-1 s (HCI
            // snoop), not by re-sending SetPairingPIN as we used to — re-pairing every tick is both
            // noisier and, on a sleeping camera, part of what got us dropped.
            currentGatt()?.writeKeepalive(
                io.longday.openaction.duml.OsmoCommands.sessionPing(
                    io.longday.openaction.duml.OsmoCommands.SESSION_KEEPALIVE
                )
            )
            host.main.postDelayed(this, 1000)
        }
    }

    private fun startKeepalive() {
        if (keepaliveOn) return
        keepaliveOn = true
        logLine("keepalive: started (0x00/0x2b every 1s, Mimo-style)")
        host.main.postDelayed(keepalive, 1000)
    }

    fun stopKeepalive() {
        if (!keepaliveOn) return
        keepaliveOn = false
        host.main.removeCallbacks(keepalive)
    }

    /**
     * The identity half of SetPairingPIN: DJI Fly's for a drone, the generic one for a camera. Both
     * call sites (first write + retry) must agree — a device keys its remembered approval on this
     * string, so two writes with different identities read as two different apps asking to pair.
     */
    private fun pairIdentity(): String =
        if (offload.model.isDrone) DronePairing.identifier(host.activity.cameraPrefs)
        else io.longday.openaction.duml.DjiPairMessagePayload.DEFAULT_IDENTIFIER

    /**
     * Paired — fetch the camera's WiFi SSID + passphrase over BLE (0x07/0x07, 0x07/0x0e) so no manual
     * entry is needed. The replies land in [onNotification] and drive the join. If the model doesn't
     * answer (older cameras), a fallback timer uses the saved password or prompts. Called once.
     */
    private fun onPaired() {
        dialogs.dismissPairingApproval()
        if (!offload.offloadMode || offload.credsRequested) return
        offload.credsRequested = true
        val network = offload.network
        val request = network.request
        if (request != null && request.awaitingBle) {
            logLine("OFFLOAD: paired again; restoring camera network")
            postDelayed({ wifi.bleRestored(request) }, 100)
            return
        }
        if (offload.network.established) return
        logLine("Paired — running Mimo's post-pair sequence, then reading WiFi creds…")
        // Paced writes: fff5 is write-without-response, so back-to-back frames drop, and an immediate
        // one also races the pairing-approval ACK. Order + spacing mirror the Mimo HCI snoop:
        //   0x53/0x10 -> (creds) 0x07/0x07 -> 0x07/0x0e
        // 0x53/0x10 is the one that matters: the camera answers 01 00 00 00 and wakes.
        val c = io.longday.openaction.duml.OsmoCommands
        postDelayed({ currentGatt()?.writeCommand(c.session5310()); logLine("sent 0x53/0x10 (wake)") }, 100)
        if (offload.model.isDrone) DronePairing.sendBleSetup(
            write = { f -> currentGatt()?.writeCommand(f) },
            schedule = { delay, action -> postDelayed(action, delay) },
            log = ::logLine,
        )
        postDelayed({ currentGatt()?.writeCommand(c.wifiQuery(0x07, id = 0x8007)) }, 900)
        postDelayed({ currentGatt()?.writeCommand(c.wifiQuery(0x0E, id = 0x800E)) }, 1400)
        postDelayed({
            if (!offload.awaitingCredentials(network)) return@postDelayed
            val addr = offload.address
            // A camera that has never been activated keeps its WiFi off — there is no AP to join and no
            // password that would help — and it says so itself, in the 0x00/0x32 state push read below.
            // Show what's actually wrong rather than a password prompt for a network that doesn't exist.
            if (offload.saysNotActivated()) {
                logLine("Camera is ${offload.activateStateName(offload.activateState)} — it has never been activated, so it has no WiFi AP to join.")
                dialogs.showNotActivated()
                return@postDelayed
            }
            when {
                offload.offloadPass.isNotEmpty() -> { logLine("No BLE creds — using the saved password."); wifi.maybeStartOffload() }
                addr != null -> {
                    val owner = currentGatt()
                    logLine("No BLE creds — asking for the password.")
                    dialogs.promptPasswordFor(addr) {
                        if (currentGatt() === owner) {
                            offload.offloadPass = dialogs.savedPassFor(addr)
                            wifi.maybeStartOffload()
                        }
                    }
                }
            }
        }, 4500)
    }

    /** Parse a `[status:1][PackString]` reply (0x07/0x07 SSID, 0x07/0x0e password): status byte, then
     *  a length-prefixed string. Returns null if malformed. */
    private fun parseStatusPackString(p: ByteArray): String? {
        if (p.size < 2) return null
        val len = p[1].toInt() and 0xFF
        if (2 + len > p.size) return null
        return String(p, 2, len, Charsets.US_ASCII)
    }

    override fun onReady(gatt: GattClient) {
        if (offload.offloadMode) setConnectProgress(FileStep.PAIR)
        // Mimo opens with 0x00/0x2b `04 00` *before* pairing — it's the first thing it writes to a
        // sleeping camera (HCI snoop). Pairing follows a beat later so the two writes don't collide
        // on fff5 (write-without-response drops back-to-back frames).
        val woke = gatt.writeCommand(
            io.longday.openaction.duml.OsmoCommands.sessionPing(
                io.longday.openaction.duml.OsmoCommands.SESSION_WAKE
            )
        )
        logLine("READY — sent session wake 0x00/0x2b[04 00] ok=$woke")
        postDelayed({
            val frame = io.longday.openaction.duml.OsmoCommands.setPairingPin(pairPin, identifier = pairIdentity())
            val ok = currentGatt()?.writeCommand(frame) ?: false
            logLine("sent SetPairingPIN ok=$ok")
        }, 120)
        // The keepalive used to re-send SetPairingPIN every 2 s, which doubled as a retry if the
        // first write dropped (fff5 is write-without-response). Now that it pings 0x00/0x2b instead,
        // retry explicitly until the camera answers — but stop once paired, so we don't re-pair.
        for (delay in longArrayOf(2500, 5000)) {
            postDelayed({
                if (!offload.credsRequested && offload.lastPairStatus == -99 && currentGatt() != null) {
                    logLine("pairing: no reply yet — re-sending SetPairingPIN")
                    // Must carry the SAME identity as the first attempt. This retry used to omit it and
                    // fall back to the camera default, so a dropped first write silently re-paired a
                    // drone under the wrong identity — and, for the rotation test, quietly undid it.
                    currentGatt()?.writeCommand(
                        io.longday.openaction.duml.OsmoCommands.setPairingPin(pairPin, identifier = pairIdentity())
                    )
                }
            }, delay)
        }
    }

    override fun onNotification(sourceChar: java.util.UUID, raw: ByteArray, parsed: DjiMessage?) {
        // The camera sends some messages as REQUESTS (flags=0x40) and drops us (~6s) if we don't
        // answer. Auto-reply with a matching response (flags=0xC0, swapped target, echoed id, a
        // single 0x00 "ok" byte). This is what keeps the paired BLE session alive.
        if (parsed != null && parsed.flags == 0x40) {
            val respTarget = ((parsed.target and 0xFF) shl 8) or ((parsed.target shr 8) and 0xFF)
            val respType = (parsed.type and 0xFFFF00) or 0xC0
            val respPayload = if (parsed.cmdSet == 0x00 && parsed.cmdId == 0x81)
                io.longday.openaction.duml.OsmoCommands.APP_DEVICE_INFO else parsed.payload
            val resp = DjiMessage(respTarget, parsed.id, respType, respPayload).encode()
            val ok = currentGatt()?.writeCommand(resp) ?: false
            val rk = (parsed.cmdSet shl 8) or parsed.cmdId
            if (offload.reqSeen.add(rk)) {
                logLine("REQ <- 0x%02x/%02x (flags40) -> responded ok=%s".format(parsed.cmdSet, parsed.cmdId, ok))
            }
            // First-time pairing: the camera signals approval as a 0x07/46 REQUEST (flags 0x40), not
            // a response — so it's handled here, before the CmdSet 0x07 block below. ACK it (done
            // above), then start offload exactly like the already-paired 0x45=0x01 path; otherwise a
            // fresh camera pairs but never proceeds to WiFi/grid. (maybeStartOffload is idempotent.)
            if (parsed.cmdSet == 0x07 && parsed.cmdId == 0x46) {
                logLine("PAIRING <- 0x07/46 APPROVED (req)")
                onPaired()
            }
            return
        }

        // Pairing and Wi-Fi responses may contain credentials. Log the outcome, not the payload.
        if (parsed != null && parsed.cmdSet == 0x07) {
            val p = parsed.payload
            when (parsed.cmdId) {
                0x45 -> {
                    val status = if (p.size >= 2) p[1].toInt() and 0xFF else -1
                    val approval = DronePairing.approval(status)
                    if (status != offload.lastPairStatus) { // retries may re-ask; only log changes
                        offload.lastPairStatus = status
                        val meaning = when (approval) {
                            DronePairing.Approval.GRANTED -> "ALREADY PAIRED"
                            DronePairing.Approval.REQUIRED -> "APPROVAL REQUIRED — approve on the camera / press the drone button 2s"
                            DronePairing.Approval.NOT_GRANTED -> "status=0x%02x".format(status)
                        }
                        logLine("PAIRING <- 0x07/45 $meaning")
                        if (approval == DronePairing.Approval.REQUIRED) dialogs.showPairingApproval()
                    }
                    // onPaired() is load-bearing and idempotent (guarded by credsRequested) — call it on
                    // EVERY already-paired reply, not only when the status *changes*. Gating it on the
                    // log-dedup above wedged the next camera: lastPairStatus lingered at 0x01 from the
                    // previous session (teardown's disconnect+close cancels onDisconnected, so it never
                    // reset), so the new camera's identical 0x01 was skipped and offload never started.
                    if (approval == DronePairing.Approval.GRANTED) onPaired()
                }
                0x46 -> {
                    logLine("PAIRING <- 0x07/46 APPROVED")
                    onPaired()
                }
                0x47 -> logLine("WIFI <- 0x07/47 result received")
                0x07 -> if (!offload.network.established) parseStatusPackString(p)?.takeIf { it.isNotEmpty() }?.let {
                    offload.offloadSsid = it
                    logLine("WIFI <- 0x07/07 SSID received")
                }
                0x0E -> if (offload.awaitingCredentials(offload.network)) {
                    val pass = parseStatusPackString(p)
                    if (!pass.isNullOrEmpty()) {
                        offload.offloadPass = pass
                        offload.address?.let { address ->
                            host.activity.cameraPrefs.edit {
                                putString("pass_$address", pass)
                            }
                        }
                        logLine("WIFI <- 0x07/0e password retrieved over BLE")
                        dialogs.dismissWifi()
                        wifi.maybeStartOffload()
                    } else logLine("WIFI <- 0x07/0e no password in reply")
                }
                else -> logLine("CMD07 <- 0x07/%02x".format(parsed.cmdId))
            }
            return
        }

        // The camera volunteers its own activation state, once a second, until it is activated —
        // 0x00/0x32 (AMT.OneTimeVerify), sub-command 0x33, state byte at 20, then a length-prefixed
        // serial. Measured against an HCI snoop of a factory-fresh Nano being activated: 155 of these
        // before, and the push stops dead afterwards. The values are DJI's own LctActivateState.
        if (parsed != null && parsed.cmdSet == 0x00 && parsed.cmdId == 0x32) {
            val p = parsed.payload
            if (p.size >= 21 && p[0].toInt() == 0x33 && p[1].toInt() == 0x33) {
                val st = p[20].toInt() and 0xFF
                if (st != offload.activateState) {
                    offload.activateState = st
                    logLine("Activation state: ${offload.activateStateName(st)}")
                }
            }
        }

        // A drone tunnels its identity beacon inside 0x51/0x01 — and sends it over BLE too, long before
        // its AP exists. Reading the serial here means the datalink never has to hunt for one.
        if (parsed != null && parsed.cmdSet == 0x51 && parsed.cmdId == 0x01 && bleDroneSerial == null) {
            io.longday.openaction.drone.DroneSerial.inTunnelFrame(parsed.payload)?.let { (s, tag) ->
                bleDroneSerial = s to tag
                logLine("drone serial received over BLE")
            }
        }

        val key = parsed?.let { (it.flags shl 16) or (it.cmdSet shl 8) or it.cmdId } ?: -1
        val n = (typeCounts[key] ?: 0) + 1
        typeCounts[key] = n
        if (n == 1) {
            if (parsed != null) logLine("NOTIFY set=0x%02x cmd=0x%02x".format(parsed.cmdSet, parsed.cmdId))
            else logLine("NOTIFY[${short(sourceChar)}] unparsed ${raw.size}B")
        } else if (n % 25 == 0) {
            val label = if (parsed != null)
                "set=0x%02x cmd=0x%02x".format(parsed.cmdSet, parsed.cmdId) else "unparsed"
            logLine("NOTIFY $label x$n")
        }
    }

    override fun onFailed(reason: String) = setupFailed()

    override fun onDisconnected() {
        offload.connecting = false
        stopKeepalive()
        offload.lastPairStatus = -99
        dialogs.dismissPairingApproval()
        if (!host.isUiAlive) return
        when {
            nav.galleryVisible || offload.xtraEstablished -> linkLost()
            offload.missingHandoffCredentials || (!offload.credsRequested && !offload.offloadTriggered) -> setupFailed()
            // After approval the normal BLE → WiFi handoff must leave the fallback timer intact.
            else -> logLine("Disconnected after pairing.")
        }
    }

    override fun onLog(s: String) = logLine(s)

    private fun short(u: java.util.UUID) = u.toString().substring(4, 8)
}
