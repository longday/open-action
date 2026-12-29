package io.longday.openaction.ui.main

import android.content.DialogInterface
import android.text.InputFilter
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import io.longday.openaction.R
import io.longday.openaction.core.LaunchReconnect
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.ui.CameraShortcuts
import io.longday.openaction.ui.ReceiveActivity
import java.util.Locale

internal class DashboardCameraMenu(
    private val host: MainHost,
    private val cameras: CameraListCoordinator,
    private val wake: CameraWakeController,
    private val streaming: () -> Boolean,
) {
    fun manage(id: String): Boolean {
        val row = cameras.rows.firstOrNull { it.mac == id && it.saved } ?: return false
        val saved = cameras.saved.all()
        val index = saved.indexOfFirst { it.mac == id }
        if (index < 0) return false
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        actions += R.string.rename_camera to { rename(id, row.name ?: row.model.name) }
        fun move(delta: Int) {
            if (cameras.saved.move(id, delta)) cameras.rebuild()
        }
        if (index > 0) actions += R.string.dashboard_move_earlier to { move(-1) }
        if (index < saved.lastIndex) actions += R.string.dashboard_move_later to { move(1) }
        if (row.model.gpsSync) {
            val label = if (LaunchReconnect.address(id) in LaunchReconnect.enabled(host.activity))
                R.string.dashboard_reconnect_disable else R.string.dashboard_reconnect_enable
            actions += label to {
                val updated = LaunchReconnect.toggle(host.activity, id)
                if (updated) cameras.rebuild()
                host.toast(host.activity.getString(if (!updated) R.string.dashboard_camera_limit
                    else if (LaunchReconnect.address(id) in LaunchReconnect.enabled(host.activity))
                        R.string.dashboard_reconnect_enable_done else R.string.dashboard_reconnect_disable_done))
            }
        }
        if (row.model.receive) actions += R.string.receive_title to {
            if (streaming()) host.toast(host.activity.getString(R.string.rtmp_stop_first))
            else ReceiveActivity.open(host.activity, id)
        }
        if (wake.wakeAvailable(id)) actions += R.string.wake_try to { wake.tryWakeCamera(id) }
        if (id.uppercase(Locale.ROOT) !in GpsSyncState.peers) {
            actions += R.string.dashboard_forget_camera to { cameras.onDelete(row) }
        }
        AlertDialog.Builder(host.activity).setTitle(row.name ?: row.model.name)
            .setItems(actions.map { host.activity.getString(it.first) }.toTypedArray()) { _, i ->
                actions[i].second()
            }.setNegativeButton(R.string.cancel, null).show()
        return true
    }

    private fun rename(id: String, current: String) {
        fun applyName(name: String?) {
            cameras.saved.rename(id, name)
            cameras.rebuild()
            CameraShortcuts.refresh(host.activity)
        }
        val input = EditText(host.activity).apply {
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(48))
            setText(current)
            setSelectAllOnFocus(true)
            setHint(R.string.rename_camera)
        }
        val dialog = AlertDialog.Builder(host.activity)
            .setTitle(R.string.rename_camera)
            .setView(input)
            .setPositiveButton(R.string.save) { _, _ -> applyName(input.text.toString()) }
            .setNegativeButton(R.string.cancel, null)
        if (cameras.saved.alias(id) != null) {
            dialog.setNeutralButton(R.string.reset_camera_name) { _, _ -> applyName(null) }
        }
        val save = dialog.show().getButton(DialogInterface.BUTTON_POSITIVE)
        save.isEnabled = false
        input.doAfterTextChanged {
            val name = it.toString().trim()
            save.isEnabled = name.isNotEmpty() && name != current
        }
    }
}
