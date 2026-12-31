package io.longday.openaction.ui

import android.bluetooth.BluetoothDevice
import io.longday.openaction.R
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.core.Availability

/**
 * Only a live scan hit provides a [device] to connect to. [availability] distinguishes
 * an unfinished search from an unsuccessful one.
 */
data class CamRow(
    val mac: String,
    val name: String?,
    val model: CameraModel,
    val inRange: Boolean,
    val saved: Boolean,
    val device: BluetoothDevice?,
    val availability: Availability,
)

internal fun Availability.label(): Int? = when (this) {
    Availability.IN_RANGE -> R.string.saved_camera_state_in_range
    Availability.SEARCHING -> R.string.saved_camera_state_searching
    Availability.NOT_FOUND -> R.string.saved_camera_state_not_found
    Availability.UNKNOWN -> null
}
