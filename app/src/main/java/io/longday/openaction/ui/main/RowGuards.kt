package io.longday.openaction.ui.main

import android.widget.Toast
import io.longday.openaction.R
import io.longday.openaction.nas.NasTransferService
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.ui.CamRow

internal class RowGuards(
    private val host: MainHost,
    private val streamActive: () -> Boolean,
) {
    /** A NAS transfer needs the camera's only BLE link until the camera is back in AP mode. */
    fun nasBlocked(): Boolean {
        if (!NasTransferService.transferring) return false
        host.toast(host.activity.getString(R.string.nas_receiving))
        return true
    }

    fun sessionBlocked(): Boolean {
        if (nasBlocked()) return true
        // Locked out while a GPS link is bound — tapping the banner is the only way forward.
        if (GpsSyncState.locked) {
            host.toast(host.activity.getString(R.string.gps_active_select_blocked))
            return true
        }
        // Same link, same problem: an RTMP session owns the BLE GATT, and the camera is on the home
        // network by then, so its AP isn't even reachable. Stop the stream first.
        if (streamActive()) {
            host.toast(host.activity.getString(R.string.rtmp_stop_first))
            return true
        }
        return false
    }

    fun notInRange(r: CamRow) {
        Toast.makeText(host.activity, host.activity.getString(R.string.camera_not_in_range, r.name ?: r.mac), Toast.LENGTH_SHORT).show()
    }
}
