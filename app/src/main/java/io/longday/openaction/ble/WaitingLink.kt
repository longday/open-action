package io.longday.openaction.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothProfile
import android.content.Context

/**
 * Notices a camera without a scan: the Bluetooth chip opens the link by itself once the camera is in range. Xiaomi
 * phones deliver no scan results while the screen is off. [changed] runs on a Bluetooth thread.
 */
@SuppressLint("MissingPermission")
internal class WaitingLink(context: Context, device: BluetoothDevice, private val changed: (linked: Boolean) -> Unit) : AutoCloseable {
    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> changed(status == BluetoothGatt.GATT_SUCCESS)
                BluetoothProfile.STATE_DISCONNECTED -> changed(false)
            }
        }
    }
    private val gatt: BluetoothGatt? = device.connectGatt(context, true, callback, BluetoothDevice.TRANSPORT_LE)

    override fun close() {
        gatt?.disconnect()
        gatt?.close()
    }
}
