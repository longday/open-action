package dev.konraditurbe.osmosis.ui.main

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import dev.konraditurbe.osmosis.R

internal class OffloadDialogs(
    private val host: MainHost,
    private val offload: OffloadState,
    private val pillName: () -> String,
    private val disconnect: () -> Unit,
) {
    // Shown while the camera/drone is waiting for the user to confirm pairing (0x07/45 → 0x02).
    // A camera confirms on its own screen; a drone (e.g. Mavic) needs a ~2 s press of its power button.
    private var pairingAlert: AlertDialog? = null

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
        host.activity.getSharedPreferences("osmosis", Context.MODE_PRIVATE).getString("pass_$addr", "") ?: ""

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
        val prefs = host.activity.getSharedPreferences("osmosis", Context.MODE_PRIVATE)
        val input = EditText(host.activity).apply {
            setHint(R.string.wifi_password_hint); setText(savedPassFor(addr)); setSelection(text.length)
        }
        AlertDialog.Builder(host.activity)
            .setTitle(host.activity.getString(R.string.wifi_password_for, offload.offloadSsid))
            .setMessage(R.string.wifi_password_message)
            .setView(input)
            .setPositiveButton(R.string.save) { _, _ ->
                val p = input.text.toString().trim()
                if (p.isEmpty()) { logLine("Password empty — not saved."); return@setPositiveButton }
                prefs.edit { putString("pass_$addr", p) }
                onSaved()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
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
    private var powerBlink: android.animation.Animator? = null

    private fun startPowerBlink(target: View) {
        powerBlink?.cancel()
        powerBlink = android.animation.ObjectAnimator.ofFloat(target, View.ALPHA, 1f, 0.15f).apply {
            duration = 900
            repeatMode = android.animation.ValueAnimator.REVERSE
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            start()
        }
    }

    fun dismissPairingApproval() {
        powerBlink?.cancel(); powerBlink = null
        pairingAlert?.dismiss(); pairingAlert = null
    }

    /** The phone's Wi-Fi is off, so the join would fail — send the user to turn it on. Apps can't enable
     *  Wi-Fi programmatically since Android 10, so open the slide-up Wi-Fi panel (settings on older); on
     *  return the Wi-Fi panel launcher re-checks and continues the join. */
    fun promptEnableWifi(launch: (Intent) -> Unit) {
        logLine("Wi-Fi is OFF — prompting to enable before the camera join.")
        AlertDialog.Builder(host.activity)
            .setTitle(R.string.wifi_off_title)
            .setMessage(R.string.wifi_off_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.turn_on_wifi) { _, _ ->
                val intent = if (Build.VERSION.SDK_INT >= 29)
                    android.content.Intent(android.provider.Settings.Panel.ACTION_WIFI)
                else android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
                runCatching { launch(intent) }
                    .onFailure { runCatching { host.activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)) } }
            }
            .setCancelable(false)
            .show()
    }
}
