package dev.konraditurbe.osmosis.ui.main

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.ble.CapabilityHints
import dev.konraditurbe.osmosis.core.BatterySeries
import dev.konraditurbe.osmosis.core.FirstRunGuide
import dev.konraditurbe.osmosis.rsdk.GpsCadence
import dev.konraditurbe.osmosis.rsdk.GpsService
import dev.konraditurbe.osmosis.rsdk.GpsSyncState
import dev.konraditurbe.osmosis.rsdk.ShootingMode
import dev.konraditurbe.osmosis.ui.PhoneLeanDialog
import dev.konraditurbe.osmosis.ui.RemoteDashboardView
import dev.konraditurbe.osmosis.ui.showBatteryHistoryDialog
import java.util.Locale

internal class SettingsDialogs(
    private val host: MainHost,
    private val roster: CameraRoster,
    private val appearance: AppearanceController,
    private val busy: () -> BusySnapshot,
    private val remoteBinder: () -> GpsService.RemoteBinder?,
    private val renderDashboard: () -> Unit,
) {
    fun showBatteryHistory() {
        val sources = listOf(BatterySeries.PHONE to host.activity.getString(R.string.battery_history_phone)) +
            roster.rows.filter { it.saved || it.mac.uppercase(Locale.ROOT) in GpsSyncState.peers }
                .map { BatterySeries.camera(it.mac) to (it.name ?: it.model.name) }
                .distinctBy { it.first }
        showBatteryHistoryDialog(host.activity, sources, GpsSyncState.selectedAddress?.let(BatterySeries::camera))
    }

    fun selectedGpsCadence() = GpsCadence.fromStored(
        host.activity.getSharedPreferences("open_action", Context.MODE_PRIVATE).getInt("gps_rate", 1),
    )

    fun gpsCadenceLabel(cadence: GpsCadence): String =
        if (cadence.hertz == 0) host.activity.getString(R.string.dashboard_gps_off)
        else host.activity.getString(R.string.dashboard_gps_rate, cadence.hertz)

    fun chooseGpsCadence() {
        if (GpsSyncState.locked) return
        val choices = GpsCadence.entries
        val dialog = AlertDialog.Builder(host.activity)
            .setTitle(R.string.dashboard_gps_settings)
            .setSingleChoiceItems(choices.map(::gpsCadenceLabel).toTypedArray(), selectedGpsCadence().ordinal) { dialog, index ->
                if (!GpsSyncState.locked) {
                    host.activity.getSharedPreferences("open_action", Context.MODE_PRIVATE).edit()
                        .putInt("gps_rate", choices[index].hertz).apply()
                    renderDashboard()
                }
                dialog.dismiss()
            }
            .setNeutralButton(R.string.cancel, null)
            .show()
        val note = TextView(dialog.context).apply {
            val inset = (24 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset / 2, inset, inset / 2)
            setTextColor(context.getColor(R.color.osmo_muted))
            textSize = 12f
            val models = CapabilityHints.gpsModelNames().joinToString(", ")
            text = buildString {
                append(context.getString(R.string.hint_gps_cadence))
                append("\n\n")
                append(context.getString(R.string.hint_gps_models, models))
            }
        }
        dialog.listView.addFooterView(note, null, false)
    }

    private fun modeLabel(mode: ShootingMode) = host.activity.getString(when (mode) {
        ShootingMode.VIDEO -> R.string.dashboard_mode_video
        ShootingMode.PHOTO -> R.string.dashboard_mode_photo
        ShootingMode.SLOW_MOTION -> R.string.dashboard_mode_slow
        ShootingMode.TIMELAPSE -> R.string.dashboard_mode_timelapse
        ShootingMode.HYPERLAPSE -> R.string.dashboard_mode_hyperlapse
        ShootingMode.SUPERNIGHT -> R.string.dashboard_mode_supernight
        ShootingMode.PANORAMIC_VIDEO -> R.string.dashboard_mode_pano_video
        ShootingMode.PANORAMIC_PHOTO -> R.string.dashboard_mode_pano_photo
        ShootingMode.PANORAMIC_HYPERLAPSE -> R.string.dashboard_mode_hyperlapse
        ShootingMode.SELFIE -> R.string.dashboard_mode_selfie
        ShootingMode.BOOST_VIDEO -> R.string.dashboard_mode_boost
        ShootingMode.VORTEX -> R.string.dashboard_mode_vortex
        ShootingMode.PANORAMIC_SUPERNIGHT -> R.string.dashboard_mode_pano_night
        ShootingMode.SINGLE_LENS_SUPERNIGHT -> R.string.dashboard_mode_single_night
    })

    fun chooseShootingMode() {
        val remote = remoteBinder() ?: return
        val target = remote.target() ?: return
        val choices = remote.modeChoices(target)
        if (choices.isEmpty()) return
        val actual = remote.observedMode(target)
        AlertDialog.Builder(host.activity).setTitle(R.string.dashboard_mode_title)
            .setSingleChoiceItems(choices.map(::modeLabel).toTypedArray(), actual?.let(choices::indexOf) ?: -1) { dialog, index ->
                dialog.dismiss()
                if (choices[index] == actual) return@setSingleChoiceItems
                val sent = remoteBinder()?.requestMode(target, choices[index]) == true
                host.toast(host.activity.getString(if (sent) R.string.remote_queued else R.string.remote_not_sent))
            }.setNegativeButton(R.string.cancel, null).show()
    }

    fun configureDashboardOptions(view: RemoteDashboardView) {
        val prefs = host.activity.getSharedPreferences("open_action", Context.MODE_PRIVATE)
        view.keepScreenOn = prefs.getBoolean("keep_awake", false)
        view.gesturesEnabled = prefs.getBoolean("remote_gestures", false)
    }

    fun showDashboardOptions(view: RemoteDashboardView) {
        if (view.controlsLocked) return
        val prefs = host.activity.getSharedPreferences("open_action", Context.MODE_PRIVATE)
        val values = booleanArrayOf(view.keepScreenOn, view.gesturesEnabled)
        AlertDialog.Builder(host.activity)
            .setTitle(R.string.dashboard_remote_settings)
            .setMultiChoiceItems(
                arrayOf(host.activity.getString(R.string.dashboard_keep_awake), host.activity.getString(R.string.dashboard_enable_gestures)),
                values,
            ) { _, index, checked -> values[index] = checked }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (!view.controlsLocked) {
                    prefs.edit().putBoolean("keep_awake", values[0]).putBoolean("remote_gestures", values[1]).apply()
                    configureDashboardOptions(view)
                }
            }.setNeutralButton(R.string.appearance_title) { _, _ ->
                if (!view.controlsLocked) appearance.showOptions()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    fun renderFirstRunGuide(view: RemoteDashboardView) {
        val seen = host.activity.getSharedPreferences("open_action", Context.MODE_PRIVATE).getInt("guide_seen", 0)
        val state = busy()
        view.renderGuide(FirstRunGuide.showOffer(seen, roster.rows.any { it.saved },
            state.foreground && view.visibility == View.VISIBLE, state.special, state.blocksFirstRunGuide()))
    }

    fun dismissFirstRunGuide(view: RemoteDashboardView) {
        host.activity.getSharedPreferences("open_action", Context.MODE_PRIVATE).edit()
            .putInt("guide_seen", FirstRunGuide.VERSION).apply()
        renderFirstRunGuide(view)
    }

    fun showQuickGuide(view: RemoteDashboardView) {
        dismissFirstRunGuide(view)
        AlertDialog.Builder(host.activity).setTitle(R.string.guide_title)
            .setMessage(listOf(R.string.guide_pair, R.string.guide_capture, R.string.guide_location,
                R.string.guide_reconnect).joinToString("\n\n", transform = host.activity::getString))
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private val phoneLean = dev.konraditurbe.osmosis.core.PhoneLean()
    private var phoneLeanDialog: PhoneLeanDialog? = null

    fun showPhoneLean() {
        phoneLeanDialog?.dismiss()
        phoneLeanDialog = PhoneLeanDialog(host.activity, phoneLean).also { it.show() }
    }

    fun resume() { phoneLeanDialog?.resume() }
    fun pause() { phoneLeanDialog?.pause() }
    fun dismiss() { phoneLeanDialog?.dismiss() }
}
