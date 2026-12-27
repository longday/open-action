package io.longday.openaction.nas

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.Handler
import android.os.Looper
import io.longday.openaction.ble.GattClient
import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.duml.OsmoCommands
import io.longday.openaction.stream.DumlReassembler
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Main-looper connection to the already paired Action 6 selected in Files. */
internal class NasGatt private constructor(context: Context, private val lost: () -> Unit) :
    GattClient.Listener, NasRadio {
    private val gatt = GattClient(context, this, retrySetup = true)
    private val ready = CompletableDeferred<Unit>()
    private val frames = DumlReassembler()
    private val handler = Handler(Looper.getMainLooper())
    private var response: ((DjiMessage) -> Unit)? = null
    private var pending: CompletableDeferred<*>? = null
    private var closed = false
    override var disconnected = false
        private set

    override fun onReady(gatt: GattClient) { ready.complete(Unit) }
    override fun onLog(s: String) = Unit // Transport diagnostics must not contain network data.

    override fun onDisconnected() {
        if (closed || disconnected) return
        disconnected = true
        val error = NasWifiFailure("BLE disconnected")
        ready.completeExceptionally(error)
        pending?.completeExceptionally(error)
        lost()
    }

    override fun onNotification(sourceChar: UUID, raw: ByteArray, parsed: DjiMessage?) {
        if (closed || disconnected) return
        for (msg in frames.feed(raw)) {
            if (msg.type == 0x810040) {
                val target = ((msg.target and 255) shl 8) or (msg.target ushr 8)
                val reply = DjiMessage(target, msg.id, msg.type or 0x80, OsmoCommands.APP_DEVICE_INFO)
                if (!gatt.writeCommand(reply.encode())) onDisconnected()
            } else response?.invoke(msg)
        }
    }

    override suspend fun <T : Any> exchange(frame: ByteArray, decode: (DjiMessage) -> T?): T {
        check(pending == null)
        val result = CompletableDeferred<T>()
        pending = result
        response = { msg -> if (!result.isCompleted) decode(msg)?.let { result.complete(it) } }
        try {
            if (closed || disconnected || !gatt.writeCommand(frame)) throw NasWifiFailure("BLE write")
            return result.await()
        } finally {
            response = null
            pending = null
        }
    }

    private val heartbeat = object : Runnable {
        private val frame = OsmoCommands.sessionPing(OsmoCommands.SESSION_KEEPALIVE)
        override fun run() {
            if (closed || disconnected) return
            if (!gatt.writeKeepalive(frame)) onDisconnected() else handler.postDelayed(this, 1000)
        }
    }

    private suspend fun pair(device: BluetoothDevice) {
        gatt.connect(device)
        ready.await()
        if (!gatt.writeCommand(OsmoCommands.sessionPing(OsmoCommands.SESSION_WAKE)))
            throw NasWifiFailure("BLE wake")
        delay(140)
        val status = exchange(OsmoCommands.setPairingPin("osmo")) {
            if (it.cmdSet == 7 && it.cmdId == 0x45 && it.id == OsmoCommands.PAIR_MSG_ID)
                it.payload.getOrNull(1)?.toInt() else null
        }
        if (status != 1) throw NasWifiFailure("pairing", status)
        handler.postDelayed(heartbeat, 1000)
        delay(370)
    }

    override fun close() {
        if (closed) return
        closed = true
        handler.removeCallbacks(heartbeat)
        gatt.close()
    }

    companion object {
        suspend fun open(context: Context, device: BluetoothDevice, lost: () -> Unit): NasGatt {
            val link = NasGatt(context, lost)
            var paired = false
            try {
                paired = withTimeoutOrNull(12_000) { link.pair(device); true } == true
                if (!paired) throw NasWifiFailure("pairing timeout")
                return link
            } finally {
                if (!paired) link.close()
            }
        }
    }
}
