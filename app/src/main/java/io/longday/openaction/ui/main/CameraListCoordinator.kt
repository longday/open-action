package io.longday.openaction.ui.main

import io.longday.openaction.cameraPrefs
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import io.longday.openaction.R
import io.longday.openaction.ble.Brand
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.core.Availability
import io.longday.openaction.core.LaunchReconnect
import io.longday.openaction.core.availability
import io.longday.openaction.core.SavedCameras
import io.longday.openaction.rsdk.CameraWake
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.rsdk.RemoteCameraTarget
import io.longday.openaction.ui.CamRow
import io.longday.openaction.ui.CameraShortcuts
import java.util.Locale

internal interface CameraRoster {
    val rows: List<CamRow>
    val saved: SavedCameras
}

internal fun CamRow.remoteTarget() = RemoteCameraTarget(mac, name ?: mac, model.rsdkDeviceId)

internal class CameraListCoordinator(
    private val host: MainHost,
    private val scan: ScanCoordinator,
    private val routes: Routes,
) : CameraRoster {
    class Routes(
        val renderDashboard: () -> Unit,
        val updateScanStatus: (List<CamRow>, List<CamRow>) -> Unit,
    )

    override val saved = SavedCameras(host.activity.cameraPrefs)
    private var camRows: List<CamRow> = emptyList()
    override val rows get() = camRows

    /** Saved cameras first, then newly scanned ones. */
    fun rebuild() {
        val scanned = scan.all()
        val byMac = scanned.associateBy { it.device.address }
        val saved = this.saved.all()
        val savedMacs = saved.mapTo(HashSet()) { it.mac }
        val savedRows = saved.map { e ->
            val c = byMac[e.mac]
            CamRow(e.mac, this.saved.alias(e.mac) ?: c?.name ?: e.name,
                c?.model ?: CameraModel.resolve(e.modelId.takeIf { it >= 0 }, e.name, Brand.of(e.mac, e.name, djiCid = e.modelId >= 0)),
                inRange = c != null, saved = true, device = c?.device,
                availability = availability(c != null, scan.scanPhase))
        }
        val newRows = scanned.filter { it.device.address !in savedMacs }.map { c ->
            CamRow(c.device.address, c.name, c.model, inRange = true, saved = false, device = c.device,
                availability = Availability.IN_RANGE)
        }
        camRows = savedRows + newRows
        routes.updateScanStatus(savedRows, newRows)
        routes.renderDashboard()
    }

    /** [release] ends the remote connection of the camera. */
    fun onDelete(r: CamRow, release: () -> Unit) {
        AlertDialog.Builder(host.activity)
            .setTitle(host.activity.getString(R.string.delete_camera_title, r.name ?: r.model.name))
            .setMessage(R.string.delete_camera_message)
            .setPositiveButton(R.string.delete) { _, _ ->
                if (r.mac.uppercase(Locale.ROOT) in GpsSyncState.peers) release()
                forgetCamera(r)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
            .getButton(AlertDialog.BUTTON_POSITIVE)
            .setTextColor(ContextCompat.getColor(host.activity, R.color.osmo_danger))
    }

    /** A forgotten camera still in range returns as NEW on rebuild. */
    private fun forgetCamera(r: CamRow) {
        if (r.mac.uppercase(Locale.ROOT) in GpsSyncState.peers) {
            host.toast(host.activity.getString(R.string.remote_not_sent))
            return
        }
        LaunchReconnect.disable(host.activity, listOf(r.mac))
        CameraWake.recentSleep.clear(r.mac)
        saved.remove(r.mac)
        host.activity.cameraPrefs.edit { remove("pass_${r.mac}") }
        if (!scan.forget(r.mac)) host.toast(host.activity.getString(R.string.companion_remove_failed))
        CameraShortcuts.refresh(host.activity)   // drop it from the launcher shortcuts too
        rebuild()
    }
}
