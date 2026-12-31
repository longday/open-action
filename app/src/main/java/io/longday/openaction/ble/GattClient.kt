package io.longday.openaction.ble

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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.longday.openaction.core.BoundedFailureLog
import io.longday.openaction.core.describeFailure
import io.longday.openaction.duml.DjiMessage
import java.util.ArrayDeque
import java.util.UUID

/**
 * Connects to an Osmo over GATT and brings up the DUML channel:
 *   connect -> MTU 517 -> discover fff0 -> enable notifications on fff4 & fff5
 *   -> write [01 00] to fff4 (arm pairing) -> onReady().
 * All notifications (raw + best-effort DUML parse) are surfaced to the listener.
 *
 * Platform callbacks, setup deadlines and owner cancellation share the main looper.
 */
@SuppressLint("MissingPermission")
class GattClient(
    private val context: Context,
    private val listener: Listener,
    // Files and the optional pre-Remote clock exchange arm DUML by writing [01 00] to fff4.
    private val armPairing: Boolean = true,
    private val retrySetup: Boolean = false,
) {
    interface Listener {
        fun onLog(s: String)
        /** The Bluetooth link is open, but its setup is not finished. */
        fun onLinked() = Unit
        fun onReady(gatt: GattClient)
        fun onNotification(sourceChar: UUID, raw: ByteArray, parsed: DjiMessage?)
        fun onDisconnected()
        fun onFailed(reason: String) = onDisconnected()
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var setup: GattSetup? = null
    private val keepaliveFailures = BoundedFailureLog(15_000)

    @Volatile
    var negotiatedMtu: Int = 23
        private set

    fun connect(device: BluetoothDevice) {
        setup?.close()
        val request = GattSetup(
            schedule = { timer, delay -> main.postDelayed(timer, delay) },
            unschedule = { main.removeCallbacks(it) },
            open = { attempt ->
                negotiatedMtu = 23
                listener.onLog("GATT: connecting")
                gatt = device.connectGatt(context, false, Callback(attempt), BluetoothDevice.TRANSPORT_LE,
                    BluetoothDevice.PHY_LE_1M_MASK, main)
                if (gatt == null) attempt.fail("rejected")
            },
            release = ::release,
            ready = { listener.onReady(this) },
            failed = listener::onFailed,
            disconnected = listener::onDisconnected,
            log = listener::onLog,
            retry = retrySetup,
        )
        setup = request
        request.start()
    }

    fun disconnect() = close()

    fun close() {
        if (Looper.myLooper() != main.looper) {
            val owner = setup
            main.post { if (setup === owner) close() }
            return
        }
        setup?.close()
        setup = null
    }

    private fun release() {
        val old = gatt ?: return
        gatt = null
        try {
            old.disconnect()
        } catch (_: SecurityException) {
            listener.onLog("GATT: disconnect permission denied")
        }
        try {
            old.close()
        } catch (_: SecurityException) {
            listener.onLog("GATT: close permission denied")
        }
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

    private inner class Callback(private val attempt: GattSetup.Attempt) : BluetoothGattCallback() {
        private val cccdQueue = ArrayDeque<BluetoothGattCharacteristic>()
        private var pending: BluetoothGattDescriptor? = null

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                attempt.dropped(status)
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (attempt.active) listener.onLinked()
                attempt.connected { g.requestMtu(517) }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            attempt.mtu(status) {
                negotiatedMtu = mtu
                listener.onLog("GATT: MTU=$mtu; discovering services")
                g.discoverServices()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            attempt.services(status) {
                val svc = g.getService(BleConstants.SERVICE_FFF0)
                    ?: return@services attempt.fail("fff0 missing", transient = false)
                for (u in listOf(BleConstants.CHAR_FFF4, BleConstants.CHAR_FFF5)) {
                    val ch = svc.getCharacteristic(u)
                        ?: return@services attempt.fail("${short(u)} missing", transient = false)
                    if (!g.setCharacteristicNotification(ch, true)) {
                        return@services attempt.fail("enable ${short(u)} rejected")
                    }
                    cccdQueue.add(ch)
                }
                writeNextCccd(g)
            }
        }

        @Suppress("DEPRECATION")
        private fun writeNextCccd(g: BluetoothGatt) {
            val ch = cccdQueue.poll() ?: run {
                attempt.notificationsEnabled(armPairing)
                if (armPairing) writeArmPairing(g)
                return
            }
            val d = ch.getDescriptor(BleConstants.CCCD)
            if (d == null) {
                listener.onLog("GATT: ${short(ch.uuid)} has no CCCD; skipping")
                writeNextCccd(g)
                return
            }
            pending = d
            val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            if (Build.VERSION.SDK_INT >= 33) {
                checkWrite(g.writeDescriptor(d, value))
            } else {
                d.value = value
                if (!g.writeDescriptor(d)) attempt.fail("write rejected")
            }
        }

        private fun checkWrite(status: Int?) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                val denied = Build.VERSION.SDK_INT >= 33 &&
                    status == BluetoothStatusCodes.ERROR_MISSING_BLUETOOTH_CONNECT_PERMISSION
                attempt.fail("write rejected${statusText(status)}", transient = !denied)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (pending !== descriptor) return
            pending = null
            attempt.request {
                if (status == BluetoothGatt.GATT_SUCCESS) writeNextCccd(g)
                else attempt.operationFailed(status)
            }
        }

        private fun writeArmPairing(g: BluetoothGatt) {
            val ch = g.getService(BleConstants.SERVICE_FFF0)?.getCharacteristic(BleConstants.CHAR_FFF4)
                ?: return attempt.fail("fff4 missing", transient = false)
            // Write-with-response so pairing follows onCharacteristicWrite.
            checkWrite(writeChar(g, ch, byteArrayOf(0x01, 0x00), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (ch.uuid == BleConstants.CHAR_FFF4) attempt.armed(status)
        }

        // API <= 32 delivers notifications here.
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (attempt.usable) dispatch(ch.uuid, ch.value ?: ByteArray(0))
        }

        // API 33+ delivers notifications here (value passed explicitly).
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (attempt.usable) dispatch(ch.uuid, value)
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
