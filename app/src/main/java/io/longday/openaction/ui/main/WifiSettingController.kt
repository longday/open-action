package io.longday.openaction.ui.main

import android.bluetooth.BluetoothManager
import android.content.DialogInterface
import android.text.InputType
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.longday.openaction.R
import io.longday.openaction.ble.WifiSetter
import io.longday.openaction.ble.WifiSetting
import io.longday.openaction.cameraPrefs
import io.longday.openaction.net.ParkedCamera
import io.longday.openaction.rsdk.GpsService
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.ui.CamRow
import io.longday.openaction.ui.CameraShortcuts

/** Changes the Wi-Fi network of the camera itself. The name on the card is separate, see [DashboardCameraMenu]. */
internal class WifiSettingController(
    private val host: MainHost,
    private val cameras: CameraListCoordinator,
    private val gps: GpsSyncCoordinator,
) {
    /** Why the camera cannot take the command now. */
    var blocker: () -> Int? = { null }
    private var setter: WifiSetter? = null
    private var progress: AlertDialog? = null
    val busy get() = setter != null

    /** What the user sees for each setting. */
    private class Texts(val title: Int, val about: Int, val allowed: Int, val changing: Int, val refused: Int, val unconfirmed: Int)

    private fun texts(setting: WifiSetting) = when (setting) {
        WifiSetting.NAME -> Texts(R.string.wifi_name_rename, R.string.wifi_name_about, R.string.wifi_name_letters,
            R.string.wifi_name_changing, R.string.wifi_name_refused, R.string.wifi_name_unconfirmed)
        WifiSetting.PASSWORD -> Texts(R.string.wifi_password_change, R.string.wifi_password_about, R.string.wifi_password_letters,
            R.string.wifi_password_changing, R.string.wifi_password_refused, R.string.wifi_password_unconfirmed)
    }

    fun edit(row: CamRow, setting: WifiSetting) {
        val texts = texts(setting)
        val current = when (setting) {
            WifiSetting.NAME -> cameras.saved.all().firstOrNull { it.mac == row.mac }?.name
            // Never filled in: the field would show the stored password to screen readers and screen dumps.
            WifiSetting.PASSWORD -> null
        }.orEmpty()
        val field = TextInputLayout(host.activity)
        // Password managers ignore importantForAutofill and offer to save the value when the app closes.
        val input = object : TextInputEditText(field.context) {
            override fun getAutofillType() = View.AUTOFILL_TYPE_NONE
        }.apply {
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                if (setting == WifiSetting.PASSWORD) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0
            setText(current)
            setSelectAllOnFocus(true)
            contentDescription = host.activity.getString(texts.title)
        }
        field.isHintEnabled = false
        field.addView(input)
        if (setting == WifiSetting.PASSWORD) field.endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        val save = AlertDialog.Builder(host.activity)
            .setTitle(texts.title)
            .setMessage(texts.about)
            .setView(FrameLayout(host.activity).apply {
                val side = (24 * resources.displayMetrics.density).toInt()
                setPadding(side, 0, side, 0)
                addView(field)
            })
            .setPositiveButton(R.string.save) { _, _ -> begin(row, setting, input.text.toString()) }
            .setNegativeButton(R.string.cancel, null)
            .show().getButton(DialogInterface.BUTTON_POSITIVE)
        save.isEnabled = setting.valid(current)
        input.doAfterTextChanged {
            val value = it.toString()
            save.isEnabled = setting.valid(value)
            field.error = if (value.isEmpty() || setting.valid(value)) null else host.activity.getString(texts.allowed)
        }
    }

    private fun begin(row: CamRow, setting: WifiSetting, value: String) {
        blocker()?.let { return host.toast(host.activity.getString(it)) }
        if (!GpsService.bluetoothReady(host.activity)) {
            return host.toast(host.activity.getString(R.string.dashboard_reconnect_bluetooth_unavailable))
        }
        // Remote holds the camera's only Bluetooth connection.
        if (GpsSyncState.locked) gps.release { change(row, setting, value, reconnect = true) }
        else change(row, setting, value, reconnect = false)
    }

    private fun change(row: CamRow, setting: WifiSetting, value: String, reconnect: Boolean) {
        if (busy) return
        ParkedCamera.close()
        val texts = texts(setting)
        val device = row.device ?: host.activity.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(row.mac)
        val dialog = AlertDialog.Builder(host.activity)
            .setTitle(texts.title)
            .setMessage(texts.changing)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ ->
                close()
                restore(row, reconnect)
            }
            .show()
        progress = dialog
        setter = WifiSetter(host.activity, setting, value, row.model.pairingToken,
            onApproval = { dialog.setMessage(host.activity.getString(R.string.pairing_approval_message)) },
        ) { result ->
            close()
            if (!host.isUiAlive) return@WifiSetter
            if (result == WifiSetter.Result.CHANGED) when (setting) {
                WifiSetting.NAME -> {
                    cameras.saved.wifiRenamed(row.mac, value)
                    cameras.rebuild()
                    CameraShortcuts.refresh(host.activity)
                }
                WifiSetting.PASSWORD -> host.activity.cameraPrefs.edit { putString("pass_${row.mac}", value) }
            }
            host.toast(when (result) {
                WifiSetter.Result.CHANGED -> when (setting) {
                    WifiSetting.NAME -> host.activity.getString(R.string.wifi_name_changed, value)
                    WifiSetting.PASSWORD -> host.activity.getString(R.string.wifi_password_changed)
                }
                WifiSetter.Result.NOT_PAIRED -> host.activity.getString(R.string.stream_pair_failed)
                WifiSetter.Result.REFUSED -> host.activity.getString(texts.refused)
                WifiSetter.Result.NO_LINK -> host.activity.getString(R.string.wifi_name_no_link)
                WifiSetter.Result.UNCONFIRMED -> host.activity.getString(texts.unconfirmed)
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
        setter?.close()
        setter = null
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
