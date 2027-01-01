package io.longday.openaction.rsdk

import android.os.SystemClock
import io.longday.openaction.camera.CameraClock
import io.longday.openaction.cameraPrefs
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import io.longday.openaction.ble.GattClient
import io.longday.openaction.core.BoundedFailureLog
import io.longday.openaction.duml.DjiMessage
import java.util.UUID
import kotlin.random.Random

/**
 * Drives the DJI **R-SDK** control session (GPS + status), ported from Osmo-GPS-Controller-Demo's
 * `connect_logic`. Transport is the shared GATT (fff0 / notify fff4 / write fff5) via [GattClient],
 * but the frames are R-SDK ([RsdkProtocol]), not media-path DUML.
 *
 * Handshake ([connect_logic_protocol_connect]): send Connection Request (0x00/0x19) → the camera
 * shows an approval popup on first use → it sends a Connection Request back with `verify_mode=2`
 * (`verify_data=0` = approved) → we ACK it → connected. Then we subscribe to camera status
 * (0x1D/0x05) and stream GPS (0x00/0x17).
 */
class RsdkController internal constructor(
    private val context: Context, private val listener: Listener, private val cameraSlot: Int = 0,
    private val retrySetup: Boolean = true,
    private val clockSchedule: CameraClock? = null,
    /**
     * Give up when the camera says nothing for this long after the link opens. A switched-off one accepts the
     * link in silence. Opening the link has its own deadline: with the screen off it can take many seconds.
     */
    private val answerWithinMs: Long? = null,
) : GattClient.Listener {

    interface Listener {
        fun onLog(s: String)
        fun onConnected()
        fun onStatus(status: RsdkProtocol.CameraStatus)
        fun onModeInfo(info: RsdkProtocol.ModeInfo)
        fun onDisconnected()
        /** Whether the camera accepted the phone's time. */
        fun onClock(accepted: Boolean) = Unit
        fun onLinked() = Unit
        /** The first R-SDK frame from a camera that is switched on. */
        fun onAnswered() = Unit
        /** The link was open, but the camera reported switching off or stopped answering. */
        fun onSilent(switchedOff: Boolean)
        fun onFailed(reason: String, approvalFailed: Boolean)
    }

    private val main = Handler(Looper.getMainLooper())
    private var gatt: GattClient? = null
    private var clock: RemoteClock? = null
    private var seq = 0
    private var connected = false
    private val subscriptionFailures = BoundedFailureLog(15_000)
    private val gpsFailures = BoundedFailureLog(15_000)
    private val approvalTimeout = Runnable {
        fail("Camera didn't approve the R-SDK connection (approve it on-screen, then retry)", approvalFailed = answered)
    }

    private var answered = false
    private val answerTimeout = Runnable { if (!answered) fail("camera does not answer") }

    // Stable per-install controller identity (the camera remembers us by these).
    private val prefs = context.cameraPrefs
    private val deviceId: Int by lazy {
        prefs.getInt("rsdk_device_id", 0).takeIf { it != 0 }
            ?: (Random.nextInt() or 1).also { prefs.edit { putInt("rsdk_device_id", it) } }
    }
    private val controllerMac: ByteArray by lazy {
        prefs.getString("rsdk_mac", null)?.let { hex -> ByteArray(6) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }
            ?: ByteArray(6).also { mac ->
                Random.nextBytes(mac)
                prefs.edit { putString("rsdk_mac", mac.joinToString("") { b -> "%02x".format(b) }) }
            }
    }

    fun connect(device: BluetoothDevice) {
        listener.onLog("R-SDK: connecting")
        val gc = GattClient(context, this, armPairing = clockSchedule != null, retrySetup = retrySetup)
        gatt = gc
        gc.connect(device)
    }

    fun disconnect() {
        clock?.cancel()
        clock = null
        main.removeCallbacks(answerTimeout)
        main.removeCallbacks(approvalTimeout)
        main.removeCallbacks(firstSubscription)
        main.removeCallbacks(statusPoll)
        connected = false
        gatt?.close(); gatt = null
    }

    private fun nextSeq(): Int { seq = (seq + 1) and 0xFFFF; return seq }

    private fun send(cmdSet: Int, cmdId: Int, cmdType: Int, payload: ByteArray, useSeq: Int = nextSeq()): Boolean {
        // A silent camera triggers a subscription poll every second.
        val subscription = cmdSet == RsdkProtocol.SET_CAMERA && cmdId == RsdkProtocol.ID_STATUS_SUB
        return gatt?.writeCommand(
            RsdkProtocol.frame(cmdSet, cmdId, cmdType, payload, useSeq),
            "R-SDK: write ($cmdSet/$cmdId)", if (subscription) subscriptionFailures else null,
        ) == true
    }

    /** Enqueue an explicit camera command; acceptance here does not confirm camera execution. */
    fun requestRecording(start: Boolean): Boolean {
        if (!connected) return false
        return gatt?.writeCommand(RsdkProtocol.frame(
            RsdkProtocol.SET_CAMERA, RsdkProtocol.ID_RECORD_CTRL, RsdkProtocol.CMD_WAIT_RESULT,
            RsdkProtocol.recordControl(deviceId, start), nextSeq(),
        ), if (start) "Remote: start recording" else "Remote: stop recording") ?: false
    }

    internal fun requestMode(modelId: Int, mode: ShootingMode): Boolean = connected &&
        gatt?.writeCommand(RsdkProtocol.frame(
            RsdkProtocol.SET_CAMERA, RsdkProtocol.ID_MODE_SWITCH, RsdkProtocol.CMD_OPTIONAL_RESPONSE,
            RsdkProtocol.modeSwitch(modelId, mode), nextSeq(),
        ), "Remote: switch mode") == true

    internal fun requestPhoto(): Boolean = requestKey(RsdkProtocol.shutterPress(), "Remote: photo")
    internal fun requestQuickSwitch(): Boolean = requestKey(RsdkProtocol.quickSwitchPress(), "Remote: quick switch")
    internal fun requestHighlight(): Boolean = requestKey(RsdkProtocol.quickSwitchPress(), "Remote: highlight")

    internal fun requestSleep(): Boolean = connected &&
        gatt?.writeCommand(RsdkProtocol.frame(
            RsdkProtocol.SET_GENERAL, RsdkProtocol.ID_POWER_MODE, RsdkProtocol.CMD_WAIT_RESULT,
            RsdkProtocol.sleepMode(), nextSeq(),
        ), "Remote: sleep") == true

    private fun requestKey(key: ByteArray, operation: String): Boolean {
        if (!connected) return false
        val link = gatt ?: return false
        val sequence = nextSeq()
        val sent = link.writeCommand(RsdkProtocol.frame(
            RsdkProtocol.SET_GENERAL, RsdkProtocol.ID_KEY_REPORT, RsdkProtocol.CMD_WAIT_RESULT,
            key, sequence,
        ), operation)
        if (sent) listener.onLog("$operation queued 00/11 seq=$sequence")
        return sent
    }

    /** Push one GPS fix (0x00/0x17). Fields already in DJI units — see [RsdkProtocol.gpsPush].
     *  Returns whether the BLE write was actually issued, so a silently dying link is visible. */
    fun sendGps(frame: ByteArray): Boolean = gatt?.writeCommand(frame, "GPS: push", gpsFailures) ?: false

    fun gpsFrame(
        yearMonthDay: Int, hourMinuteSecond: Int, lon1e7: Int, lat1e7: Int, heightMm: Int,
        speedNorthCmS: Float, speedEastCmS: Float, speedDownCmS: Float,
        vertAccMm: Int, horizAccMm: Int, speedAccCmS: Int, satellites: Int,
    ): ByteArray = RsdkProtocol.frame(
        RsdkProtocol.SET_GENERAL, RsdkProtocol.ID_GPS_PUSH, RsdkProtocol.CMD_NO_RESPONSE,
        RsdkProtocol.gpsPush(yearMonthDay, hourMinuteSecond, lon1e7, lat1e7, heightMm,
            speedNorthCmS, speedEastCmS, speedDownCmS, vertAccMm, horizAccMm, speedAccCmS, satellites),
        nextSeq(),
    )

    // ---- GattClient.Listener -------------------------------------------------

    override fun onLog(s: String) = listener.onLog(s)

    override fun onLinked() {
        listener.onLinked()
        main.removeCallbacks(answerTimeout)
        answerWithinMs?.let { main.postDelayed(answerTimeout, it) }
    }

    override fun onFailed(reason: String) = fail(reason)

    override fun onReady(g: GattClient) {
        if (clockSchedule == null) return startControl()
        val setup = RemoteClock(
            later = { delay, action -> main.postDelayed(action, delay) },
            write = { g.writeCommand(it, "Remote: clock setup") },
            ready = { result ->
                clock = null
                if (result == 0) clockSchedule.requested(SystemClock.elapsedRealtime())
                listener.onLog("Remote: clock response=${result ?: "unconfirmed"}")
                listener.onClock(result == 0)
                startControl()
            },
        )
        clock = setup
        setup.start()
    }

    private fun startControl() {
        // STEP 1: send the Connection Request. verify_mode=0 → camera decides / shows a code popup.
        val verifyData = Random.nextInt(0, 10000)
        listener.onLog("R-SDK: sending connection request (approve on the camera if prompted)…")
        send(RsdkProtocol.SET_GENERAL, RsdkProtocol.ID_CONNECTION, RsdkProtocol.CMD_WAIT_RESULT,
            RsdkProtocol.connectionRequest(deviceId, controllerMac, verifyMode = 0, verifyData = verifyData))
        main.postDelayed(approvalTimeout, 40_000)
    }

    override fun onNotification(sourceChar: UUID, raw: ByteArray, parsed: DjiMessage?) {
        if (parsed != null) {
            clock?.receive(parsed)
            return
        }
        val f = RsdkProtocol.parse(raw)
        if (f == null) {
            // Dropping these silently made "the camera sends no status" and "it sends status we can't
            // read" the same observation. A frame the camera addressed to us and we threw away is
            // worth a line — capped, because a mis-framed link would otherwise flood the log.
            if (raw.isNotEmpty() && (raw[0].toInt() and 0xFF) == 0xAA && unparsed++ < 20) {
                val len = if (raw.size >= 3) ((raw[1].toInt() and 0xFF) or ((raw[2].toInt() and 0xFF) shl 8)) and 0x03FF else -1
                listener.onLog("R-SDK: unparsed frame, ${raw.size}B on the wire, header says ${len}B" +
                    (if (len > raw.size) " (fragmented)" else ""))
            }
            return
        }
        val status = if (f.cmdSet == RsdkProtocol.SET_CAMERA && f.cmdId == RsdkProtocol.ID_STATUS_PUSH) {
            RsdkProtocol.parseCameraStatus(f.payload)
        } else null
        if (status?.asleep == true) {
            main.post {
                if (!connected) return@post
                disconnect()
                listener.onSilent(switchedOff = true)
            }
            return
        }
        if (!answered) {
            answered = true
            main.post { if (gatt != null) listener.onAnswered() }
        }
        when {
            f.cmdSet == RsdkProtocol.SET_GENERAL && f.cmdId == RsdkProtocol.ID_CONNECTION -> onConnectionFrame(f)
            f.cmdSet == RsdkProtocol.SET_GENERAL && f.cmdId == RsdkProtocol.ID_KEY_REPORT && f.isResponse -> {
                val code = f.payload.singleOrNull()?.toInt()?.and(0xff)
                listener.onLog("Remote: 00/11 response seq=${f.seq} bytes=${f.payload.size} code=${code ?: "unknown"}")
            }
            f.cmdSet == RsdkProtocol.SET_GENERAL && f.cmdId == RsdkProtocol.ID_POWER_MODE &&
                f.isResponse && f.payload.size == 1 ->
                listener.onLog("Remote: power mode response code=${f.payload[0].toInt() and 0xff}")
            f.cmdSet == RsdkProtocol.SET_CAMERA && f.cmdId == RsdkProtocol.ID_STATUS_PUSH ->
                status?.also { feed.received(SystemClock.elapsedRealtime(), numeric = true) }
                    ?.let { main.post { listener.onStatus(it) } }
                    ?: listener.onLog("R-SDK: status push too short to decode (${f.payload.size}B)")
            // Some Action 6 sessions report only text mode. This does not confirm recording.
            f.cmdSet == RsdkProtocol.SET_CAMERA && f.cmdId == RsdkProtocol.ID_STATUS_PUSH_NEW ->
                RsdkProtocol.parseNewCameraStatus(f.payload)?.also { feed.received(SystemClock.elapsedRealtime(), numeric = false) }
                    ?.let { main.post { listener.onModeInfo(it) } }
                    ?: listener.onLog("R-SDK: new status push not in the documented shape (${f.payload.size}B)")
            // Anything else the camera volunteers: we asked for a subscription and this is what came
            // back, so name it rather than discard it.
            else -> if (unhandled++ < 20)
                listener.onLog("R-SDK: unhandled %02x/%02x type=0x%02x %dB"
                    .format(f.cmdSet, f.cmdId, f.cmdType, f.payload.size))
        }
    }

    private var unparsed = 0
    private var unhandled = 0

    /** Subscribe: push_mode 3 = periodic + on-change, push_freq 20 (2 Hz, fixed) — DJI's own values. */
    private fun subscribeStatus() = send(
        RsdkProtocol.SET_CAMERA, RsdkProtocol.ID_STATUS_SUB, RsdkProtocol.CMD_NO_RESPONSE,
        RsdkProtocol.statusSubscription(pushMode = 3, pushFreq = 20),
    )

    /** The stack is often still busy with the handshake reply. Without a retry the recording state stays unknown for seconds. */
    private val firstSubscription = object : Runnable {
        private var attempts = 0

        override fun run() {
            if (!connected) return
            if (!subscribeStatus() && ++attempts < SUBSCRIBE_ATTEMPTS) main.postDelayed(this, SUBSCRIBE_RETRY_MS)
            else main.postDelayed(statusPoll, STATUS_POLL_MS)
        }
    }

    private val feed = StatusFeed()
    private var polling = false

    /**
     * Keep the status feed alive on a camera that answers the subscription **once**.
     *
     * An Action 6 replies to `0x1D/0x05` with a single `0x1D/0x06` and then never pushes again — not
     * periodically, not when the mode changes, not when recording starts — so a client that subscribes
     * and waits, as DJI's demo does, shows the mode the camera happened to be in at connect for the
     * rest of the session.
     *
     * Re-subscribing only when the feed has gone quiet leaves a camera that *does* push properly
     * completely alone: on those, this never fires a single extra frame.
     */
    private val statusPoll = object : Runnable {
        override fun run() {
            if (!connected) return
            val now = SystemClock.elapsedRealtime()
            if (feed.needsPoll(now)) {
                if (feed.silent) {
                    disconnect()
                    listener.onSilent(switchedOff = false)
                    return
                }
                if (!polling && feed.hasStatus) {
                    polling = true
                    listener.onLog("R-SDK: camera answers the status subscription once — polling it instead")
                }
                if (feed.stalled(now, subscribeStatus())) {
                    fail("Camera silent and status writes rejected")
                    return
                }
            }
            main.postDelayed(this, STATUS_POLL_MS)
        }
    }

    /** The camera's side of the 0x00/0x19 handshake — its approval/rejection command frame. */
    private fun onConnectionFrame(f: RsdkProtocol.Frame) {
        if (connected) return
        if (f.isResponse) { // an early response frame: ret_code at payload[4]
            if (f.payload.size > 4 && f.payload[4].toInt() != 0)
                fail("Camera rejected the connection (ret_code=${f.payload[4].toInt()})", approvalFailed = true)
            return
        }
        // Command frame = connection_request_command_frame: verify_mode @26, verify_data @27 (u16 LE).
        if (f.payload.size < 29) return
        val verifyMode = f.payload[26].toInt() and 0xFF
        val verifyData = (f.payload[27].toInt() and 0xFF) or ((f.payload[28].toInt() and 0xFF) shl 8)
        if (verifyMode != 2) { listener.onLog("R-SDK: unexpected verify_mode=$verifyMode"); return }
        if (verifyData != 0) return fail("Camera rejected the R-SDK connection", approvalFailed = true)

        // Approved → ACK with the camera's seq, then we're connected.
        main.removeCallbacks(approvalTimeout)
        send(RsdkProtocol.SET_GENERAL, RsdkProtocol.ID_CONNECTION, RsdkProtocol.ACK_NO_RESPONSE,
            RsdkProtocol.connectionResponse(deviceId, retCode = 0, cameraReserved = cameraSlot), useSeq = f.seq)
        connected = true
        // A camera that just woke up can approve before the clock exchange ends. A connection request sent
        // after that makes it stop answering.
        clock?.cancel()
        clock = null
        listener.onLog("R-SDK: connected — subscribing to camera status")
        main.post(firstSubscription)
        listener.onConnected()
    }

    override fun onDisconnected() {
        clock?.cancel()
        clock = null
        main.removeCallbacks(answerTimeout)
        main.removeCallbacks(approvalTimeout)
        main.removeCallbacks(firstSubscription)
        main.removeCallbacks(statusPoll)
        connected = false
        listener.onDisconnected()
    }

    private companion object {
        /** How often to check the status feed. Also the poll rate on a camera that needs one. */
        const val STATUS_POLL_MS = 1000L
        const val SUBSCRIBE_RETRY_MS = 50L
        const val SUBSCRIBE_ATTEMPTS = 20
    }

    private fun fail(reason: String, approvalFailed: Boolean = false) {
        disconnect()
        listener.onFailed(reason, approvalFailed)
    }
}
