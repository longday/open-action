package dev.konraditurbe.osmosis.ui.main

import androidx.appcompat.app.AlertDialog
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.core.LaunchReconnect
import dev.konraditurbe.osmosis.rsdk.GpsSyncState
import java.util.Locale

internal class DashboardCameraMenu(
    private val host: MainHost,
    private val cameras: CameraListCoordinator,
    private val wake: CameraWakeController,
) {
    fun manage(id: String): Boolean {
        val row = cameras.rows.firstOrNull { it.mac == id && it.saved } ?: return false
        val saved = cameras.saved.all()
        val index = saved.indexOfFirst { it.mac == id }
        if (index < 0) return false
        val actions = mutableListOf<Pair<Int, Int>>()
        if (index > 0) actions += R.string.dashboard_move_earlier to -1
        if (index < saved.lastIndex) actions += R.string.dashboard_move_later to 1
        if (row.model.gpsSync) {
            val label = if (LaunchReconnect.address(id) in LaunchReconnect.enabled(host.activity))
                R.string.dashboard_reconnect_disable else R.string.dashboard_reconnect_enable
            actions += label to 2
        }
        if (wake.wakeAvailable(id)) actions += R.string.wake_try to 3
        if (id.uppercase(Locale.ROOT) !in GpsSyncState.peers) actions += R.string.dashboard_forget_camera to 0
        if (actions.isEmpty()) return false
        AlertDialog.Builder(host.activity).setTitle(row.name ?: row.model.name)
            .setItems(actions.map { host.activity.getString(it.first) }.toTypedArray()) { _, i ->
                val delta = actions[i].second
                if (delta == 3) {
                    wake.tryWakeCamera(id)
                } else if (delta == 2) {
                    val updated = LaunchReconnect.toggle(host.activity, id)
                    host.toast(host.activity.getString(if (!updated) R.string.dashboard_camera_limit
                        else if (LaunchReconnect.address(id) in LaunchReconnect.enabled(host.activity))
                            R.string.dashboard_reconnect_enable_done else R.string.dashboard_reconnect_disable_done))
                } else if (delta != 0) {
                    if (cameras.saved.move(id, delta)) cameras.rebuild()
                } else if (id.uppercase(Locale.ROOT) !in GpsSyncState.peers) {
                    cameras.onDelete(row)
                }
            }.setNegativeButton(R.string.cancel, null).show()
        return true
    }
}
