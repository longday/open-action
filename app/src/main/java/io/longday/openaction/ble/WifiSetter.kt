package io.longday.openaction.ble

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.Handler
import android.os.Looper
import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.duml.OsmoCommands
import io.longday.openaction.duml.djiPackString
import io.longday.openaction.stream.DumlReassembler
import io.longday.openaction.ui.main.logLine
import java.util.UUID

internal enum class WifiSetting(val min: Int, val get: Int, val set: Int) {
    NAME(1, get = 0x07, set = 0x08),
    PASSWORD(8, get = 0x0E, set = 0x0D);

    /** The camera accepts more, but not every phone and camera screen shows it. */
    fun valid(value: String) = value.length in min..MAX &&
        value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

    companion object {
        const val MAX = 32

        /** `[status][length][value]`; null for a refusal or a damaged reply. */
        fun read(reply: ByteArray): String? {
            if (reply.size < 2 || reply[0].toInt() != 0 || reply.size != 2 + (reply[1].toInt() and 0xFF)) return null
            return String(reply, 2, reply.size - 2, Charsets.UTF_8)
        }
    }
}

/** Gives the camera's own Wi-Fi network a new name or password over Bluetooth and reads it back. Main thread only. */
internal class WifiSetter(
    private val context: Context,
    private val setting: WifiSetting,
    private val value: String,
    private val token: String,
    private val onApproval: () -> Unit,
    private val onDone: (Result) -> Unit,
) : GattClient.Listener {
    enum class Result { CHANGED, NOT_PAIRED, REFUSED, NO_LINK, UNCONFIRMED }

    private enum class Step(val tries: Int) { PAIR(8), SET(3), CHECK(3) }

    private val main = Handler(Looper.getMainLooper())
    private val reassembler = DumlReassembler()
    private var gatt: GattClient? = null
    private var step = Step.PAIR
    private var tries = 0

    fun start(device: BluetoothDevice, delay: Long) {
        val client = GattClient(context, this, armPairing = true, retrySetup = true)
        gatt = client
        main.postDelayed({ client.connect(device) }, delay)
    }

    fun close() {
        main.removeCallbacksAndMessages(null)
        val current = gatt
        gatt = null
        current?.close()
    }

    private fun finish(result: Result) {
        if (gatt == null) return
        logLine("Wi-Fi $setting: $result")
        close()
        onDone(result)
    }

    // Writes have no response, so a lost one is sent again. Each of these can be repeated.
    private val send = object : Runnable {
        override fun run() {
            if (++tries > step.tries) return finish(if (step == Step.PAIR) Result.NOT_PAIRED else Result.UNCONFIRMED)
            gatt?.writeCommand(when (step) {
                Step.PAIR -> OsmoCommands.setPairingPin(token)
                Step.SET -> OsmoCommands.wifiQuery(setting.set, djiPackString(value), id = 0x8000 or setting.set)
                Step.CHECK -> OsmoCommands.wifiQuery(setting.get, id = 0x8000 or setting.get)
            })
            main.postDelayed(this, RETRY_MS)
        }
    }

    private fun go(next: Step, delay: Long = 0) {
        step = next
        tries = 0
        main.removeCallbacks(send)
        main.postDelayed(send, delay)
    }

    private val keepalive = object : Runnable {
        override fun run() {
            gatt?.writeKeepalive(OsmoCommands.sessionPing(OsmoCommands.SESSION_KEEPALIVE))
            main.postDelayed(this, 1000)
        }
    }

    override fun onLog(s: String) = logLine(s)

    override fun onReady(gatt: GattClient) {
        gatt.writeCommand(OsmoCommands.sessionPing(OsmoCommands.SESSION_WAKE))
        go(Step.PAIR, 120)
        main.postDelayed(keepalive, 1000)
    }

    override fun onNotification(sourceChar: UUID, raw: ByteArray, parsed: DjiMessage?) {
        for (frame in reassembler.feed(raw)) if (gatt != null) receive(frame)
    }

    private fun receive(frame: DjiMessage) {
        if (frame.flags == 0x40) {
            // The camera drops a phone that leaves its requests unanswered.
            val target = ((frame.target and 0xFF) shl 8) or ((frame.target shr 8) and 0xFF)
            val payload = if (frame.cmdSet == 0x00 && frame.cmdId == 0x81) OsmoCommands.APP_DEVICE_INFO else frame.payload
            gatt?.writeCommand(DjiMessage(target, frame.id, (frame.type and 0xFFFF00) or 0xC0, payload).encode())
            if (step == Step.PAIR && frame.cmdSet == WIFI && frame.cmdId == APPROVED) go(Step.SET)
            return
        }
        if (frame.flags and 0x80 == 0 || frame.cmdSet != WIFI) return
        when {
            step == Step.PAIR && frame.cmdId == PAIR -> when (frame.payload.getOrNull(1)?.toInt()) {
                1 -> go(Step.SET)
                2 -> onApproval()
            }
            step == Step.SET && frame.cmdId == setting.set ->
                if (frame.payload.firstOrNull()?.toInt() == 0) go(Step.CHECK, 500) else finish(Result.REFUSED)
            step == Step.CHECK && frame.cmdId == setting.get ->
                finish(if (WifiSetting.read(frame.payload) == value) Result.CHANGED else Result.UNCONFIRMED)
        }
    }

    override fun onDisconnected() =
        finish(if (step == Step.PAIR) Result.NO_LINK else Result.UNCONFIRMED)

    private companion object {
        const val WIFI = 0x07
        const val PAIR = 0x45
        const val APPROVED = 0x46
        const val RETRY_MS = 8000L
    }
}
