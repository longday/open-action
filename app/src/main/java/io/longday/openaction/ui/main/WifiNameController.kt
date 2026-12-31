package io.longday.openaction.ui.main

import android.bluetooth.BluetoothManager
import android.content.DialogInterface
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import io.longday.openaction.R
import io.longday.openaction.ble.WifiName
import io.longday.openaction.ble.WifiRenamer
import io.longday.openaction.net.ParkedCamera
import io.longday.openaction.rsdk.GpsService
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.ui.CamRow
import io.longday.openaction.ui.CameraShortcuts

/** Renames the network of the camera itself. The name on the card is separate, see [DashboardCameraMenu]. */
internal class WifiNameController(
    private val host: MainHost,
    private val cameras: CameraListCoordinator,
    private val gps: GpsSyncCoordinator,
) {
    /** Why the camera cannot take the command now. */
    var blocker: () -> Int? = { null }
    private var renamer: WifiRenamer? = null
    private var progress: AlertDialog? = null
    val busy get() = renamer != null

    fun edit(row: CamRow) {
        val current = cameras.saved.all().firstOrNull { it.mac == row.mac }?.name ?: return
        val input = EditText(host.activity).apply {
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(WifiName.MAX))
            setText(current)
            setSelectAllOnFocus(true)
            setHint(R.string.wifi_name_rename)
        }
        val save = AlertDialog.Builder(host.activity)
            .setTitle(R.string.wifi_name_rename)
            .setMessage(R.string.wifi_name_about)
            .setView(FrameLayout(host.activity).apply {
                val side = (24 * resources.displayMetrics.density).toInt()
                setPadding(side, 0, side, 0)
                addView(input)
            })
            .setPositiveButton(R.string.save) { _, _ -> begin(row, input.text.toString()) }
            .setNegativeButton(R.string.cancel, null)
            .show().getButton(DialogInterface.BUTTON_POSITIVE)
        save.isEnabled = WifiName.valid(current)
        input.doAfterTextChanged {
            val name = it.toString()
            save.isEnabled = WifiName.valid(name)
            input.error = if (name.isEmpty() || WifiName.valid(name)) null else host.activity.getString(R.string.wifi_name_letters)
        }
    }

    private fun begin(row: CamRow, name: String) {
        blocker()?.let { return host.toast(host.activity.getString(it)) }
        if (!GpsService.bluetoothReady(host.activity)) {
            return host.toast(host.activity.getString(R.string.dashboard_reconnect_bluetooth_unavailable))
        }
        // Remote holds the camera's only Bluetooth connection.
        if (GpsSyncState.locked) gps.release { change(row, name, reconnect = true) }
        else change(row, name, reconnect = false)
    }

    private fun change(row: CamRow, name: String, reconnect: Boolean) {
        if (busy) return
        ParkedCamera.close()
        val device = row.device ?: host.activity.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(row.mac)
        val dialog = AlertDialog.Builder(host.activity)
            .setTitle(R.string.wifi_name_rename)
            .setMessage(R.string.wifi_name_changing)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ ->
                close()
                restore(row, reconnect)
            }
            .show()
        progress = dialog
        renamer = WifiRenamer(host.activity, name, row.model.pairingToken,
            onApproval = { dialog.setMessage(host.activity.getString(R.string.pairing_approval_message)) },
        ) { result ->
            close()
            if (!host.isUiAlive) return@WifiRenamer
            if (result == WifiRenamer.Result.CHANGED) {
                cameras.saved.wifiRenamed(row.mac, name)
                cameras.rebuild()
                CameraShortcuts.refresh(host.activity)
            }
            host.toast(when (result) {
                WifiRenamer.Result.CHANGED -> host.activity.getString(R.string.wifi_name_changed, name)
                WifiRenamer.Result.NOT_PAIRED -> host.activity.getString(R.string.stream_pair_failed)
                WifiRenamer.Result.REFUSED -> host.activity.getString(R.string.wifi_name_refused)
                WifiRenamer.Result.NO_LINK -> host.activity.getString(R.string.wifi_name_no_link)
                WifiRenamer.Result.UNCONFIRMED -> host.activity.getString(R.string.wifi_name_unconfirmed)
            })
            restore(row, reconnect)
        }.also { it.start(device, if (reconnect) RELEASE_MS else 0) }
    }

    private fun restore(row: CamRow, reconnect: Boolean) {
        if (reconnect) host.main.postDelayed({
            if (host.isUiAlive && !GpsSyncState.locked && blocker() == null) gps.remoteFor(row.mac)?.let {
                GpsService.start(host.activity, it.camera, it.cadence)
            }
        }, RESTORE_MS)
    }

    fun close() {
        renamer?.close()
        renamer = null
        progress?.dismiss()
        progress = null
    }

    private companion object {
        /**
         * Android keeps the closed Bluetooth connection for 4 s. A client that joins it finds the camera still
         * in Remote's protocol, silent to these commands. Remote itself can join it.
         */
        const val RELEASE_MS = 6000L
        const val RESTORE_MS = 1000L
    }
}
