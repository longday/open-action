package io.longday.openaction.stream

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.Handler
import android.os.Looper
import io.longday.openaction.R
import io.longday.openaction.ble.GattClient
import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.duml.OsmoCommands
import java.util.UUID

/** Action 6 reports this parameter after the RTMP receiver disappears. Other 0x8E
 * messages include setup, stabilization and start/stop replies, not delivery status. */
internal fun DjiMessage.receiverWarning(): Boolean {
    if (flags != 0x40 || cmdSet != 0x02 || cmdId != 0x8E || payload.size != 19) return false
    return payload[0].toInt() == 1 && payload[1].toInt() == 1 &&
        payload[2].toInt() == 0x49 && payload[3].toInt() == 0 && payload[4].toInt() == 14 &&
        payload[16].toInt() == 3 && payload[17].toInt() == 4 && payload[18].toInt() == 2
}

/**
 * Drives DJI's RTMP livestream sequence over the same BLE DUML channel the media path uses:
 * pair -> prepare (stage 1+2) -> ConnectToWiFi -> optional stabilization -> configure -> start.
 * Ported from github.com/xaionaro-go/djictl (CC0), `ble connect-wifi-and-start-streaming`.
 *
 * The camera joins the *home* network here, so its own AP goes away and with it every offload
 * path in the app. [stop] is therefore the only clean exit — see MEDIA_PROTOCOL.md § RTMP.
 *
 * Every step is a request/reply pair on fff5, which is write-without-response: frames drop, so
 * each step is retried and any stale reply is drained first (djictl's Request does the same).
 * Start and Stop also match the echoed message id: both share 0x02/0x8E with stabilization.
 */
internal class RtmpStreamer(
    private val context: Context,
    private val listener: Listener,
) : GattClient.Listener {

    interface Listener {
        fun onLog(s: String)
        /** Entering a setup operation. Approval waits are part of pairing. */
        fun onStep(step: StreamStep, awaitingApproval: Boolean = false)
        /** Includes recovery after a rejected or unanswered Start, even if Stop cannot be sent. */
        fun onStopAttempt()
        /** The camera accepted the start frame. From here on, [stop] must be sent to end it. */
        fun onStreaming()
        fun onReceiverWarning()
        /** Called when a value changes. */
        fun onReadings(readings: StreamReadings)
        fun onStopSent()
        fun onDone(reason: String?, canResume: Boolean = false)
    }

    /** Protocol bytes, not labels — the UI resolves them from [OsmoCommands]' tables. */
    class StreamSettings(
        val ssid: String,
        val psk: String,
        val url: String,
        val resolutionByte: Int,
        val bitrateKbps: Int,
        val fpsByte: Int,
        /** Stabilization value; null on models djictl never sends it to (everything but Action 4/5). */
        val eisByte: Int?,
        val action5Pro: Boolean,
        val pin: String,
        val identifier: String,
        val stopOnly: Boolean,
    )

    private val main = Handler(Looper.getMainLooper())
    private var gatt: GattClient? = null

    @Volatile var isStreaming = false
        private set
    @Volatile private var closed = false
    @Volatile private var ready = false

    // Object, not Any(): this lock's callers use wait/notifyAll, which only Object exposes.
    private val lock = Object()
    private var reply: DjiMessage? = null
    private var pairApproved = false

    private var readings = StreamReadings()
    private val pushes = HashSet<Int>()
    private val reassembler = DumlReassembler()

    fun start(device: BluetoothDevice, settings: StreamSettings) {
        listener.onLog("RTMP: connecting to ${device.address}")
        val gc = GattClient(context, this, armPairing = true, retrySetup = true)
        gatt = gc
        closed = false
        ready = false
        pendingSettings = settings
        gc.connect(device)
        main.postDelayed(keepalive, KEEPALIVE_MS)
    }

    private val commands = StreamCommands(
        schedule = { task, delay -> main.postDelayed(task, delay) },
        cancelTimer = { main.removeCallbacks(it) },
        send = { stop ->
            if (stop) listener.onStopAttempt()
            val sent = gatt?.writeCommand(if (stop) OsmoCommands.stopStream() else OsmoCommands.startStream()) == true
            listener.onLog("RTMP: sent ${if (stop) "StopStreaming" else "StartStreaming"} ok=$sent")
            if (stop && sent) listener.onStopSent()
            sent
        },
        started = {
            isStreaming = true
            listener.onStreaming()
        },
        finished = { result ->
            listener.onLog("RTMP: $result")
            val reason = when (result) {
                StreamCommands.Result.CANCELLED -> null
                StreamCommands.Result.STOP_ACKNOWLEDGED -> context.getString(R.string.stream_stop_check)
                StreamCommands.Result.START_FAILED -> context.getString(R.string.stream_start_timeout)
                StreamCommands.Result.STOP_UNCONFIRMED -> context.getString(R.string.stream_stop_unconfirmed)
            }
            isStreaming = false
            disconnect()
            listener.onDone(reason, result.canResume)
        },
    )

    fun stop() {
        if (!closed) commands.stop()
    }

    private fun disconnect() {
        closed = true
        main.removeCallbacks(keepalive)
        synchronized(lock) { lock.notifyAll() }
        gatt?.disconnect(); gatt?.close(); gatt = null
    }

    /** Mimo repeats 0x00/0x2b `01 01` for the whole session; the camera drops a silent link. */
    private val keepalive = object : Runnable {
        override fun run() {
            if (closed) return
            // Before onReady there is no fff5 to write to.
            if (ready) gatt?.writeKeepalive(OsmoCommands.sessionPing(OsmoCommands.SESSION_KEEPALIVE))
            main.postDelayed(this, KEEPALIVE_MS)
        }
    }

    // ---- request/response -------------------------------------------------------------------

    private fun awaitReply(set: Int, id: Int, timeoutMs: Long): DjiMessage? {
        val end = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (!closed) {
                val r = reply
                if (r != null && (r.flags and 0x80) != 0 && r.cmdSet == set && r.cmdId == id) {
                    reply = null
                    return r
                }
                val left = end - System.currentTimeMillis()
                if (left <= 0) return null
                lock.wait(left)
            }
        }
        return null
    }

    private fun request(
        frame: ByteArray, set: Int, id: Int, what: String, attempts: Int = 2,
    ): DjiMessage? {
        for (attempt in 1..attempts) {
            if (closed) return null
            synchronized(lock) { reply = null } // a reply already queued would satisfy the wrong wait
            val ok = gatt?.writeCommand(frame) ?: false
            listener.onLog("RTMP: sent $what ok=$ok (attempt $attempt)")
            val r = awaitReply(set, id, STEP_TIMEOUT_MS)
            if (r != null) return r
            // The pairing approval arrives as a request, not the status reply we are waiting for.
            if (pairApproved && set == 0x07 && id == 0x45) return null
            listener.onLog("RTMP: no reply to $what")
        }
        return null
    }

    /** Pairing is the one step that waits for a human, so it retries for a minute. */
    private fun pair(s: StreamSettings): Boolean {
        pairApproved = false
        val end = System.currentTimeMillis() + PAIR_TIMEOUT_MS
        while (!closed && System.currentTimeMillis() < end) {
            val r = request(OsmoCommands.setPairingPin(s.pin, identifier = s.identifier), 0x07, 0x45, "SetPairingPIN")
            val status = r?.payload?.let { if (it.size >= 2) it[1].toInt() and 0xFF else -1 } ?: -1
            when (status) {
                0x01 -> { listener.onLog("RTMP: already paired"); return true }
                0x02 -> listener.onStep(StreamStep.PAIRING, awaitingApproval = true)
            }
            if (pairApproved) return true
        }
        return false
    }

    /** Runs on a background thread — [request] blocks. */
    private fun runSequence(s: StreamSettings) {
        try {
            listener.onStep(StreamStep.PAIRING)
            if (!pair(s)) return fail(context.getString(R.string.stream_pair_failed))
            if (s.stopOnly) {
                main.post {
                    if (!closed) commands.stopExisting()
                }
                return
            }

            listener.onStep(StreamStep.PREPARATION)
            val st1 = request(OsmoCommands.prepareLiveStreamStage1(), 0x02, 0xE1, "prepare (stage 1)")
            if (st1 == null || st1.payload.isEmpty() || st1.payload[0].toInt() != 0x00)
                return fail(context.getString(R.string.stream_prepare_rejected))
            if (request(OsmoCommands.prepareLiveStreamStage2(), 0x02, 0x8E, "prepare (stage 2)") == null)
                return fail(context.getString(R.string.stream_prepare_timeout))

            listener.onStep(StreamStep.WIFI)
            val wifi = request(OsmoCommands.connectWifi(s.ssid, s.psk), 0x07, 0x47, "ConnectToWiFi",
                attempts = 3)
            if (wifi == null || wifi.payload.size < 2 || wifi.payload[0].toInt() != 0x00)
                return fail(context.getString(R.string.stream_join_failed))

            if (s.eisByte != null) {
                listener.onStep(StreamStep.STABILIZATION)
                request(OsmoCommands.setImageStabilization(s.eisByte, s.action5Pro),
                    0x02, 0x8E, "SetImageStabilization")
                    ?: return fail(context.getString(R.string.stream_eis_timeout))
            }

            listener.onStep(StreamStep.CONFIGURATION)
            val cfg = request(
                OsmoCommands.configureStream(s.resolutionByte, s.bitrateKbps, s.fpsByte, s.url, s.action5Pro),
                0x08, 0x78, "ConfigureStreaming",
            ) ?: return fail(context.getString(R.string.stream_config_timeout))
            if (cfg.payload.isNotEmpty() && cfg.payload[0].toInt() != 0x00)
                return fail(context.getString(R.string.stream_config_rejected))

            listener.onStep(StreamStep.START_ACK)
            main.post { if (!closed) commands.start() }
        } catch (e: Exception) {
            listener.onLog("RTMP: ${e.javaClass.simpleName} at ${e.stackTrace.firstOrNull()}")
            fail(context.getString(R.string.stream_failed))
        }
    }

    private fun fail(reason: String) {
        // stop() already disconnected and reported while a step was in flight — don't overwrite it.
        if (closed) return
        isStreaming = false
        listener.onLog("RTMP: $reason")
        disconnect()
        listener.onDone(reason)
    }

    // ---- GattClient.Listener ----------------------------------------------------------------

    override fun onLog(s: String) = listener.onLog(s)

    override fun onReady(gatt: GattClient) {
        ready = true
        listener.onLog("RTMP: GATT ready — waking the session")
        gatt.writeCommand(OsmoCommands.sessionPing(OsmoCommands.SESSION_WAKE))
        main.postDelayed({
            if (!closed) pendingSettings?.let { Thread { runSequence(it) }.start() }
        }, 120)
    }

    /** The settings handed to [start], held so onReady can kick the sequence off the binder thread. */
    private var pendingSettings: StreamSettings? = null

    override fun onNotification(sourceChar: UUID, raw: ByteArray, parsed: DjiMessage?) {
        val frames = reassembler.feed(raw)
        for (f in frames) {
            observe(f)
            // The camera sends some messages as REQUESTS (flags 0x40) and drops us (~6 s) if we
            // don't answer. Same auto-reply MainActivity uses on the media path.
            if (f.flags == 0x40) {
                val respTarget = ((f.target and 0xFF) shl 8) or ((f.target shr 8) and 0xFF)
                val respType = (f.type and 0xFFFF00) or 0xC0
                val respPayload = if (f.cmdSet == 0x00 && f.cmdId == 0x81)
                    OsmoCommands.APP_DEVICE_INFO else f.payload
                gatt?.writeCommand(DjiMessage(respTarget, f.id, respType, respPayload).encode())
                if (commands.mayBeSending && f.receiverWarning()) {
                    listener.onLog("RTMP: receiver warning observing=${commands.observing}")
                    commands.receiverWarning()
                    if (!closed) listener.onReceiverWarning()
                }
                if (f.cmdSet == 0x07 && f.cmdId == 0x46) {
                    listener.onLog("RTMP: pairing approved")
                    pairApproved = true
                    synchronized(lock) { lock.notifyAll() }
                }
                continue
            }
            // Only replies answer a request.
            if (f.flags and 0x80 == 0) continue
            if (f.cmdSet == 0x02 && f.cmdId == 0x8E) {
                if (commands.mayBeSending) {
                    listener.onLog("RTMP: control reply id=${f.id.toString(16)} rc=${f.payload.firstOrNull()}")
                }
                commands.reply(f.id, f.payload)
            }
            synchronized(lock) {
                reply = f
                lock.notifyAll()
            }
        }
    }

    private fun observe(f: DjiMessage) {
        if (f.flags and 0x80 != 0) return
        // Names each kind of push once: which ones arrive during a stream differs between cameras.
        if (pushes.size < 40 && pushes.add(f.cmdSet shl 8 or f.cmdId)) {
            listener.onLog("RTMP: push %02x/%02x %dB".format(f.cmdSet, f.cmdId, f.payload.size))
        }
        val next = readings.observe(f)
        if (next == readings) return
        if (next.battery != readings.battery) listener.onLog("RTMP: camera battery ${next.battery}%")
        if ((next.recordedS == null) != (readings.recordedS == null)) {
            listener.onLog("RTMP: camera records: ${next.recordedS != null}")
        }
        readings = next
        listener.onReadings(next)
    }

    override fun onDisconnected() {
        val wasStreaming = commands.mayBeSending
        commands.close()
        isStreaming = false
        main.removeCallbacks(keepalive)
        synchronized(lock) { lock.notifyAll() }
        // We closed it ourselves (stop, or the end of a failed step) and already reported; staying
        // quiet here is what keeps the dialog from flashing "Disconnected" over the real reason.
        if (closed) return
        closed = true
        listener.onDone(context.getString(if (wasStreaming) R.string.stream_link_lost else R.string.stream_disconnected))
    }

    private companion object {
        const val KEEPALIVE_MS = 1000L
        const val STEP_TIMEOUT_MS = 8000L
        const val PAIR_TIMEOUT_MS = 60_000L
    }
}
