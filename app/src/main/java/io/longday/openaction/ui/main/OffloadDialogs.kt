package io.longday.openaction.ui.main

import android.animation.Animator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.animation.AccelerateDecelerateInterpolator
import io.longday.openaction.cameraPrefs
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import io.longday.openaction.R

internal class OffloadDialogs(
    private val host: MainHost,
    private val offload: OffloadState,
    private val pillName: () -> String,
    private val disconnect: () -> Unit,
) {
    // Shown while the camera/drone is waiting for the user to confirm pairing (0x07/45 → 0x02).
    // A camera confirms on its own screen; a drone (e.g. Mavic) needs a ~2 s press of its power button.
    private var pairingAlert: AlertDialog? = null
    private var wifiAlert: AlertDialog? = null

    fun dismissWifi() {
        wifiAlert?.dismiss()
        wifiAlert = null
    }

    fun showWifi(dialog: AlertDialog.Builder) {
        dismissWifi()
        wifiAlert = dialog.show().also { alert ->
            alert.setOnDismissListener { if (wifiAlert === alert) wifiAlert = null }
        }
    }

    fun showLoss(owner: CameraNetwork.Request, canDismiss: Boolean, retry: () -> Unit, leave: () -> Unit) {
        showWifi(AlertDialog.Builder(host.activity)
            .setTitle(R.string.stream_disconnected)
            .setPositiveButton(R.string.library_retry_connection) { _, _ ->
                if (offload.network.request === owner) retry()
            }
            .setNegativeButton(R.string.back_to_cameras) { _, _ ->
                if (offload.network.request === owner) leave()
            }
            .setCancelable(canDismiss))
    }

    /** Neither the advert id nor the name matched: the camera defaults are a guess, so say so first. */
    fun warnUnrecognized(device: BluetoothDevice, name: String?, modelId: Int?, onConfirmed: () -> Unit) {
        val label = name ?: device.address
        logLine("unrecognized model: $label (${device.address}) id=" +
            (modelId?.let { "0x%04x".format(it) } ?: "none") + " — asking before connecting")
        AlertDialog.Builder(host.activity)
            .setTitle(R.string.unrecognized_model_title)
            .setMessage(host.activity.getString(R.string.unrecognized_model_message, label))
            .setNegativeButton(R.string.cancel) { _, _ -> logLine("unrecognized model: cancelled") }
            .setPositiveButton(R.string.connect_anyway) { _, _ ->
                logLine("unrecognized model: connecting anyway with the generic camera defaults")
                onConfirmed()
            }
            .show()
    }

    /** Password is stored per-camera (by MAC). No global fallback — that would leak one camera's
     *  password to another (e.g. the Nano's onto the Xtra). */
    fun savedPassFor(addr: String): String =
        host.activity.cameraPrefs.getString("pass_$addr", "") ?: ""

    /**
     * Shown instead of the password prompt when the camera reports it has never been activated
     * ([OffloadState.saysNotActivated]) — it keeps its WiFi off, so there is no network any password would reach.
     *
     * There is no Activate button because there is nothing we could put behind it: activation is a
     * challenge-response the camera answers only to DJI's servers (0x00/0x32, see the protocol map),
     * so pointing at Mimo is the honest answer rather than a placeholder.
     */
    fun showNotActivated() {
        AlertDialog.Builder(host.activity)
            .setTitle(host.activity.getString(R.string.camera_not_activated_title, pillName()))
            .setMessage(R.string.camera_not_activated_message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** Per-camera password capture (keyed by MAC). SSID comes from the BLE device name. */
    fun promptPasswordFor(addr: String, onSaved: () -> Unit) {
        val prefs = host.activity.cameraPrefs
        val input = EditText(host.activity).apply {
            setHint(R.string.wifi_password_hint); setText(savedPassFor(addr)); setSelection(text.length)
        }
        val owner = offload.network
        val request = owner.request
        showWifi(AlertDialog.Builder(host.activity)
            .setTitle(host.activity.getString(R.string.wifi_password_for, offload.offloadSsid))
            .setMessage(R.string.wifi_password_message)
            .setView(input)
            .setPositiveButton(R.string.save) { dialog, _ ->
                if (owner !== offload.network || owner.request !== request || owner.established ||
                    wifiAlert !== dialog) return@setPositiveButton
                val p = input.text.toString().trim()
                if (p.isEmpty()) { logLine("Password empty — not saved."); return@setPositiveButton }
                prefs.edit { putString("pass_$addr", p) }
                onSaved()
            }
            .setNegativeButton(R.string.cancel, null))
    }

    /**
     * Prompt the user to confirm the pairing on the device.
     *
     * A camera says so on its own screen, so words are enough. A drone has no screen — the user has to
     * find one unlabelled button on the back of an aircraft they may have just unboxed — so it gets the
     * illustration, with the button blinking the same blue the aircraft's own lights use.
     */
    fun showPairingApproval() {
        if (!host.isUiAlive) return
        pairingAlert?.dismiss()
        val b = AlertDialog.Builder(host.activity)
            .setTitle(host.activity.getString(R.string.pairing_approval_title, offload.model.name))
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ -> disconnect() }
        if (offload.model.isDrone) {
            val view = host.activity.layoutInflater.inflate(R.layout.dialog_drone_approval, null)
            view.findViewById<TextView>(R.id.approvalText).text = host.activity.getString(R.string.drone_approval_message)
            startPowerBlink(view.findViewById(R.id.powerBlink))
            b.setView(view)
        } else {
            b.setMessage(R.string.pairing_approval_message)
        }
        pairingAlert = b.show()
    }

    /**
     * Pulse the blue power-button overlay while the dialog is up: a slow fade in/out that reads as the
     * button waiting to be pressed, matching the aircraft's own LEDs.
     *
     * Held so [dismissPairingApproval] can cancel it — an infinite animator on a detached view keeps
     * the view (and this Activity) reachable, and would otherwise outlive the dialog.
     */
    private var powerBlink: Animator? = null

    private fun startPowerBlink(target: View) {
        powerBlink?.cancel()
        powerBlink = ObjectAnimator.ofFloat(target, View.ALPHA, 1f, 0.15f).apply {
            duration = 900
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    fun dismissPairingApproval() {
        powerBlink?.cancel(); powerBlink = null
        pairingAlert?.dismiss(); pairingAlert = null
    }

    /** The phone's Wi-Fi is off, so the join would fail — send the user to turn it on. Apps can't enable
     *  Wi-Fi programmatically since Android 10, so open the slide-up Wi-Fi panel if available; on
     *  return the Wi-Fi panel launcher re-checks and continues the join. */
    fun promptEnableWifi(launch: (Intent) -> Unit) {
        logLine("Wi-Fi is OFF — prompting to enable before the camera join.")
        showWifi(AlertDialog.Builder(host.activity)
            .setTitle(R.string.wifi_off_title)
            .setMessage(R.string.wifi_off_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.turn_on_wifi) { _, _ ->
                runCatching { launch(Intent(Settings.Panel.ACTION_WIFI)) }
                    .onFailure { runCatching { host.activity.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) } }
            }
            .setCancelable(false))
    }
}
