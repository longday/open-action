package dev.konraditurbe.osmosis.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.SystemClock
import dev.konraditurbe.osmosis.core.BoundedFailureLog
import dev.konraditurbe.osmosis.core.describeFailure
import dev.konraditurbe.osmosis.duml.DjiMessage
import java.util.ArrayDeque
import java.util.UUID

/**
 * Connects to an Osmo over GATT and brings up the DUML channel:
 *   connect -> MTU 517 -> discover fff0 -> enable notifications on fff4 & fff5
 *   -> write [01 00] to fff4 (arm pairing) -> onReady().
 * All notifications (raw + best-effort DUML parse) are surfaced to the listener.
 *
 * Callbacks arrive on a binder thread; the listener implementation must marshal to UI.
 */
@SuppressLint("MissingPermission")
class GattClient(
    private val context: Context,
    private val listener: Listener,
    // Media path arms pairing by writing [01 00] to fff4 before onReady. The R-SDK flow doesn't
    // (it drives its own 0x00/0x19 handshake), so it connects with armPairing = false.
    private val armPairing: Boolean = true,
) {
    interface Listener {
        fun onLog(s: String)
        fun onReady(gatt: GattClient)
        fun onNotification(sourceChar: UUID, raw: ByteArray, parsed: DjiMessage?)
        fun onDisconnected()
        fun onFailed(reason: String) {}
    }

    private var gatt: BluetoothGatt? = null
    private val keepaliveFailures = BoundedFailureLog(15_000)
    private val cccdQueue = ArrayDeque<BluetoothGattCharacteristic>()

    @Volatile
    var negotiatedMtu: Int = 23
        private set

    fun connect(device: BluetoothDevice) {
        listener.onLog("GATT: connecting to ${device.address} ...")
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        gatt?.disconnect()
    }

    fun close() {
        try {
            gatt?.close()
        } catch (e: Exception) {
            listener.onLog(describeFailure("GATT: close", e))
        }
        gatt = null
    }

    internal fun writeKeepalive(bytes: ByteArray) = writeCommand(bytes, "GATT: keepalive", keepaliveFailures)

    /** Each periodic sender owns a separate limit; user commands always report their own cause. */
    internal fun writeCommand(
        bytes: ByteArray, operation: String = "GATT: write", failures: BoundedFailureLog? = null,
    ): Boolean {
        val g = gatt
        if (g == null) {
            if (failures.shouldReport()) listener.onLog("$operation failed: GATT closed")
            return false
        }
        return try {
            val ch = g.getService(BleConstants.SERVICE_FFF0)?.getCharacteristic(BleConstants.CHAR_FFF5)
            if (ch == null) {
                if (failures.shouldReport()) listener.onLog("$operation failed: fff5 missing")
                return false
            }
            val status = writeChar(g, ch, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
            val sent = status == BluetoothGatt.GATT_SUCCESS
            if (sent) failures?.succeeded()
            else if (failures.shouldReport()) listener.onLog("$operation rejected${statusText(status)}")
            sent
        } catch (e: RuntimeException) {
            if (failures.shouldReport()) listener.onLog(describeFailure(operation, e))
            false
        }
    }

    private fun BoundedFailureLog?.shouldReport() = this == null || shouldLog(SystemClock.elapsedRealtime())

    private fun statusText(status: Int?) = if (status == null) "" else " (status=$status)"

    // Pre-33 reports only a Boolean. Preserve the platform status when available.

    @Suppress("DEPRECATION")
    private fun writeChar(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: Int,
    ): Int? {
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(ch, value, writeType)
        } else {
            ch.writeType = writeType
            ch.value = value
            if (g.writeCharacteristic(ch)) BluetoothGatt.GATT_SUCCESS else null
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    listener.onLog("GATT: connected (status=$status); requesting MTU 517")
                    if (!g.requestMtu(517)) listener.onLog("GATT: request MTU rejected")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    listener.onLog("GATT: disconnected (status=$status)")
                    listener.onDisconnected()
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            negotiatedMtu = mtu
            listener.onLog("GATT: MTU=$mtu (status=$status); discovering services")
            if (!g.discoverServices()) listener.onLog("GATT: discover services rejected")
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(BleConstants.SERVICE_FFF0)
            if (status != BluetoothGatt.GATT_SUCCESS || svc == null) {
                val reason = "Camera services not found (status=$status)"
                listener.onLog("GATT: $reason. Present: " + g.services.joinToString { short(it.uuid) })
                listener.onFailed(reason)
                return
            }
            listener.onLog("GATT: fff0 chars: " + svc.characteristics.joinToString { short(it.uuid) })
            cccdQueue.clear()
            for (u in listOf(BleConstants.CHAR_FFF4, BleConstants.CHAR_FFF5)) {
                svc.getCharacteristic(u)?.let {
                    if (!g.setCharacteristicNotification(it, true)) {
                        listener.onLog("GATT: enable notifications on ${short(it.uuid)} rejected")
                    }
                    cccdQueue.add(it)
                }
            }
            writeNextCccd(g)
        }

        @Suppress("DEPRECATION")
        private fun writeNextCccd(g: BluetoothGatt) {
            val ch = cccdQueue.poll() ?: run {
                if (armPairing) writeArmPairing(g) else listener.onReady(this@GattClient)
                return
            }
            val d = ch.getDescriptor(BleConstants.CCCD)
            if (d == null) {
                listener.onLog("GATT: ${short(ch.uuid)} has no CCCD; skipping")
                writeNextCccd(g)
                return
            }
            val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            if (Build.VERSION.SDK_INT >= 33) {
                val status = g.writeDescriptor(d, value)
                if (status != BluetoothStatusCodes.SUCCESS) {
                    listener.onLog("GATT: write CCCD for ${short(ch.uuid)} rejected (status=$status)")
                }
            } else {
                d.value = value
                if (!g.writeDescriptor(d)) listener.onLog("GATT: write CCCD for ${short(ch.uuid)} rejected")
            }
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            listener.onLog("GATT: notify enabled on ${short(descriptor.characteristic.uuid)} (status=$status)")
            writeNextCccd(g)
        }

        private fun writeArmPairing(g: BluetoothGatt) {
            val ch = g.getService(BleConstants.SERVICE_FFF0)?.getCharacteristic(BleConstants.CHAR_FFF4)
            if (ch == null) {
                listener.onReady(this@GattClient)
                return
            }
            // Write-with-response so we can sequence pairing AFTER this completes (onCharacteristicWrite).
            val status = writeChar(g, ch, byteArrayOf(0x01, 0x00), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            val ok = status == BluetoothGatt.GATT_SUCCESS
            listener.onLog("GATT: writing [01 00] to fff4 (arm pairing) issued=$ok${statusText(status)}")
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (ch.uuid == BleConstants.CHAR_FFF4) {
                listener.onLog("GATT: fff4 arm write complete (status=$status)")
                listener.onReady(this@GattClient)
            }
        }

        // API <= 32 delivers notifications here.
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            dispatch(ch.uuid, ch.value ?: ByteArray(0))
        }

        // API 33+ delivers notifications here (value passed explicitly).
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            dispatch(ch.uuid, value)
        }
    }

    private fun dispatch(sourceChar: UUID, value: ByteArray) {
        val parsed = try {
            DjiMessage.fromBytes(value)
        } catch (_: Exception) {
            // R-SDK notifications are not DUML; the listener still receives their raw bytes.
            null
        }
        listener.onNotification(sourceChar, value, parsed)
    }

    private fun short(u: UUID) = u.toString().substring(4, 8)
}
