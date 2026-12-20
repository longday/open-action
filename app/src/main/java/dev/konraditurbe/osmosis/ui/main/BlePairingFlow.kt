package dev.konraditurbe.osmosis.ui.main

import android.content.Context
import android.os.Looper
import dev.konraditurbe.osmosis.ble.CameraModel
import dev.konraditurbe.osmosis.ble.GattClient
import dev.konraditurbe.osmosis.drone.DronePairing
import dev.konraditurbe.osmosis.duml.DjiMessage

internal class BlePairingFlow(
    private val host: MainHost,
    private val offload: OffloadState,
    private val dialogs: OffloadDialogs,
    private val wifi: WifiDatalinkFlow,
    private val nav: MainNavigation,
    private val currentGatt: () -> GattClient?,
    private val setConnectProgress: (Int) -> Unit,
    private val linkLost: () -> Unit,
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
                dev.konraditurbe.osmosis.duml.OsmoCommands.sessionPing(
                    dev.konraditurbe.osmosis.duml.OsmoCommands.SESSION_KEEPALIVE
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
        if (offload.model.isDrone) DronePairing.identifier(host.activity.getSharedPreferences("osmosis", Context.MODE_PRIVATE))
        else dev.konraditurbe.osmosis.duml.DjiPairMessagePayload.DEFAULT_IDENTIFIER

    /**
     * Paired — fetch the camera's WiFi SSID + passphrase over BLE (0x07/0x07, 0x07/0x0e) so no manual
     * entry is needed. The replies land in [onNotification] and drive the join. If the model doesn't
     * answer (older cameras), a fallback timer uses the saved password or prompts. Called once.
     */
    private fun onPaired() {
        // GATT notifications are dispatched straight off the BluetoothGattCallback, which is not
        // guaranteed to be the main thread — GattClient says as much, and `showPairingApproval` is
        // already posted for that reason. Everything below touches dialogs, animators and Activity
        // state, so hop first.
        //
        // This was load-bearing, not hygiene: `dismissPairingApproval` cancels the blink animator, and
        // ValueAnimator.cancel() throws AndroidRuntimeException outright on a thread with no Looper.
        // It threw before the dismiss AND before the credentials request, so a drone that had just
        // been approved sat with the dialog still up and the flow dead — recoverable only by
        // cancelling and reconnecting, which then took the silent already-paired path.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            logLine("onPaired: hopping to main from \"${Thread.currentThread().name}\"")
            host.main.post { onPaired() }
            return
        }
        dialogs.dismissPairingApproval()
        if (!offload.offloadMode || offload.credsRequested) return
        offload.credsRequested = true
        logLine("Paired — running Mimo's post-pair sequence, then reading WiFi creds…")
        // Paced writes: fff5 is write-without-response, so back-to-back frames drop, and an immediate
        // one also races the pairing-approval ACK. Order + spacing mirror the Mimo HCI snoop:
        //   0x53/0x10 -> (creds) 0x07/0x07 -> 0x07/0x0e
        // 0x53/0x10 is the one that matters: the camera answers 01 00 00 00 and wakes.
        val c = dev.konraditurbe.osmosis.duml.OsmoCommands
        host.main.postDelayed({ currentGatt()?.writeCommand(c.session5310()); logLine("sent 0x53/0x10 (wake)") }, 100)
        if (offload.model.isDrone) DronePairing.sendBleSetup(
            write = { f -> currentGatt()?.writeCommand(f) },
            schedule = { delay, action -> host.main.postDelayed(action, delay) },
            log = ::logLine,
        )
        host.main.postDelayed({ currentGatt()?.writeCommand(c.wifiQuery(0x07, id = 0x8007)) }, 900)
        host.main.postDelayed({ currentGatt()?.writeCommand(c.wifiQuery(0x0E, id = 0x800E)) }, 1400)
        host.main.postDelayed({
            if (offload.offloadTriggered) return@postDelayed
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
                addr != null -> { logLine("No BLE creds — asking for the password."); dialogs.promptPasswordFor(addr) { offload.offloadPass = dialogs.savedPassFor(addr); wifi.maybeStartOffload() } }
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
        if (offload.offloadMode) setConnectProgress(15) // GATT connected + services ready
        // Mimo opens with 0x00/0x2b `04 00` *before* pairing — it's the first thing it writes to a
        // sleeping camera (HCI snoop). Pairing follows a beat later so the two writes don't collide
        // on fff5 (write-without-response drops back-to-back frames).
        val woke = gatt.writeCommand(
            dev.konraditurbe.osmosis.duml.OsmoCommands.sessionPing(
                dev.konraditurbe.osmosis.duml.OsmoCommands.SESSION_WAKE
            )
        )
        logLine("READY — sent session wake 0x00/0x2b[04 00] ok=$woke")
        host.main.postDelayed({
            val frame = dev.konraditurbe.osmosis.duml.OsmoCommands.setPairingPin(pairPin, identifier = pairIdentity())
            val ok = currentGatt()?.writeCommand(frame) ?: false
            logLine("sent SetPairingPIN(pin=\"$pairPin\" id=\"${pairIdentity().take(8)}…\") ok=$ok")
        }, 120)
        // The keepalive used to re-send SetPairingPIN every 2 s, which doubled as a retry if the
        // first write dropped (fff5 is write-without-response). Now that it pings 0x00/0x2b instead,
        // retry explicitly until the camera answers — but stop once paired, so we don't re-pair.
        for (delay in longArrayOf(2500, 5000)) {
            host.main.postDelayed({
                if (!offload.credsRequested && offload.lastPairStatus == -99 && currentGatt() != null) {
                    logLine("pairing: no reply yet — re-sending SetPairingPIN")
                    // Must carry the SAME identity as the first attempt. This retry used to omit it and
                    // fall back to the camera default, so a dropped first write silently re-paired a
                    // drone under the wrong identity — and, for the rotation test, quietly undid it.
                    currentGatt()?.writeCommand(
                        dev.konraditurbe.osmosis.duml.OsmoCommands.setPairingPin(pairPin, identifier = pairIdentity())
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
                dev.konraditurbe.osmosis.duml.OsmoCommands.APP_DEVICE_INFO else parsed.payload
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
                logLine("PAIRING <- 0x07/46 APPROVED (req)  [${parsed.payload.toHex()}]")
                onPaired()
            }
            return
        }

        // Pairing/WiFi responses (CmdSet 0x07) are load-bearing — always log them in full.
        if (parsed != null && parsed.cmdSet == 0x07) {
            val p = parsed.payload
            when (parsed.cmdId) {
                0x45 -> {
                    val status = if (p.size >= 2) p[1].toInt() and 0xFF else -1
                    if (status != offload.lastPairStatus) { // retries may re-ask; only log changes
                        offload.lastPairStatus = status
                        val meaning = when (status) {
                            0x01 -> "ALREADY PAIRED"
                            0x02 -> "APPROVAL REQUIRED — approve on the camera / press the drone button 2s"
                            else -> "status=0x%02x".format(status)
                        }
                        logLine("PAIRING <- 0x07/45 $meaning  [${p.toHex()}]")
                        if (status == 0x02) host.main.post { dialogs.showPairingApproval() }
                    }
                    // onPaired() is load-bearing and idempotent (guarded by credsRequested) — call it on
                    // EVERY already-paired reply, not only when the status *changes*. Gating it on the
                    // log-dedup above wedged the next camera: lastPairStatus lingered at 0x01 from the
                    // previous session (teardown's disconnect+close cancels onDisconnected, so it never
                    // reset), so the new camera's identical 0x01 was skipped and offload never started.
                    if (status == 0x01) onPaired()
                }
                0x46 -> {
                    logLine("PAIRING <- 0x07/46 APPROVED  [${p.toHex()}]")
                    onPaired()
                }
                0x47 -> logLine("WIFI <- 0x07/47 result  [${p.toHex()}]")
                0x07 -> parseStatusPackString(p)?.takeIf { it.isNotEmpty() }?.let { // GetWifiSsid reply
                    offload.offloadSsid = it
                    logLine("WIFI <- 0x07/07 SSID = \"$it\"")
                }
                0x0E -> { // GetWifiPassword reply — never log the value, only its length
                    val pass = parseStatusPackString(p)
                    if (!pass.isNullOrEmpty()) {
                        offload.offloadPass = pass
                        offload.address?.let { host.activity.getSharedPreferences("osmosis", Context.MODE_PRIVATE).edit().putString("pass_$it", pass).apply() }
                        logLine("WIFI <- 0x07/0e password retrieved over BLE (${pass.length} chars)")
                        wifi.maybeStartOffload()
                    } else logLine("WIFI <- 0x07/0e no password in reply")
                }
                else -> logLine("CMD07 <- 0x07/%02x  [%s]".format(parsed.cmdId, p.toHex()))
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
            dev.konraditurbe.osmosis.drone.DroneSerial.inTunnelFrame(parsed.payload)?.let { (s, tag) ->
                bleDroneSerial = s to tag
                logLine("drone serial over BLE: ${String(s, Charsets.US_ASCII)} " +
                    "(${s.size} chars, tag 0x%02x)".format(tag))
            }
        }

        val key = parsed?.let { (it.flags shl 16) or (it.cmdSet shl 8) or it.cmdId } ?: -1
        val n = (typeCounts[key] ?: 0) + 1
        typeCounts[key] = n
        if (n == 1) {
            if (parsed != null) logLine("NOTIFY ${parsed.format().truncatePayload()}")
            else logLine("NOTIFY[${short(sourceChar)}] raw ${raw.toHex()}")
        } else if (n % 25 == 0) {
            val label = if (parsed != null)
                "set=0x%02x cmd=0x%02x".format(parsed.cmdSet, parsed.cmdId) else "unparsed"
            logLine("NOTIFY $label x$n")
        }
    }

    override fun onDisconnected() {
        offload.connecting = false
        stopKeepalive()
        offload.lastPairStatus = -99
        host.main.post {
            dialogs.dismissPairingApproval()
            if (!host.isUiAlive) return@post
            // A BLE drop before the grid is the normal control→WiFi handoff (status=8) — ignore it.
            // A drop while the gallery is up (status=19, camera terminated) means the camera is gone:
            // the gallery is now stale, so tear the session down and return to the camera selector.
            if (nav.galleryVisible) {
                logLine("Camera link lost — returning to camera list.")
                linkLost()
            } else {
                logLine("Disconnected.")
                // A drop after pairing is the normal WiFi handoff (keep the progress bar going);
                // a drop before pairing means the connection failed early — clear the bar.
                if (!offload.offloadTriggered) setConnectProgress(0)
            }
        }
    }

    override fun onLog(s: String) = logLine(s)

    private fun short(u: java.util.UUID) = u.toString().substring(4, 8)
}
