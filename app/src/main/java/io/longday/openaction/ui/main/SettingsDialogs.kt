package io.longday.openaction.ui.main

import android.content.Context
import android.os.SystemClock
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.view.isVisible
import io.longday.openaction.core.ErrorReports
import io.longday.openaction.core.LaunchReconnect
import io.longday.openaction.R
import io.longday.openaction.ble.CapabilityHints
import io.longday.openaction.core.BatterySeries
import io.longday.openaction.core.FirstRunGuide
import io.longday.openaction.core.PhoneLean
import io.longday.openaction.rsdk.CameraLinks
import io.longday.openaction.rsdk.GpsCadence
import io.longday.openaction.rsdk.GpsService
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.rsdk.SearchStarter
import io.longday.openaction.rsdk.ShootingMode
import io.longday.openaction.ui.HistoryKind
import io.longday.openaction.ui.PhoneLeanDialog
import io.longday.openaction.ui.RemoteDashboardView
import io.longday.openaction.ui.HistoryLink
import io.longday.openaction.ui.showHistoryDialog
import java.util.Locale

internal class SettingsDialogs(
    private val host: MainHost,
    private val roster: CameraRoster,
    private val appearance: AppearanceController,
    private val busy: () -> BusySnapshot,
    private val remoteBinder: () -> GpsService.RemoteBinder?,
    private val renderDashboard: () -> Unit,
) {
    fun showBatteryHistory(address: String?) {
        val sources = listOf(BatterySeries.PHONE to host.activity.getString(R.string.battery_history_phone)) +
            roster.rows.filter { it.saved || it.mac.equals(address, true) || it.mac.uppercase(Locale.ROOT) in GpsSyncState.peers }
                .map { BatterySeries.camera(it.mac) to (it.name ?: it.model.name) }
                .distinctBy { it.first }
        val selected = address?.let(BatterySeries::camera) ?: BatterySeries.PHONE
        showHistoryDialog(host.activity, sources, selected)
    }

    fun showStorageHistory(address: String) =
        cameraHistory(address, BatterySeries.storage(address), HistoryKind.STORAGE)

    fun showConnectionHistory(address: String, onAir: () -> Boolean) {
        val peer = address.uppercase(Locale.ROOT)
        cameraHistory(address, BatterySeries.camera(address), HistoryKind.CONNECTIONS, HistoryLink(
            phase = { GpsSyncState.peers[peer] ?: GpsSyncState.Phase.STOPPED },
            onAir = onAir,
            since = { GpsSyncState.durations.since(peer, SystemClock.elapsedRealtime()) },
            options = if (roster.rows.none { it.saved && it.model.gpsSync && it.mac.equals(address, true) }) emptyList() else listOf(
                HistoryLink.Option(R.string.camera_auto_connect, R.drawable.ic_auto_connect, { peer in LaunchReconnect.enabled(host.activity) }) {
                    if (LaunchReconnect.toggle(host.activity, peer)) renderDashboard()
                    else host.toast(host.activity.getString(R.string.dashboard_camera_limit))
                },
                HistoryLink.Option(R.string.camera_open_remote, R.drawable.ic_open_at_launch, { peer == LaunchReconnect.opened(host.activity) }) { on ->
                    LaunchReconnect.open(host.activity, peer.takeIf { on })
                    renderDashboard()
                },
            ),
            disconnect = {
                if (remoteBinder()?.disconnect(peer) != true) host.toast(host.activity.getString(R.string.remote_not_sent))
            },
        ))
    }

    private fun cameraHistory(address: String, key: String, kind: HistoryKind, link: HistoryLink? = null) {
        val row = roster.rows.firstOrNull { it.mac.equals(address, ignoreCase = true) }
        val name = row?.name ?: row?.model?.name ?: host.activity.getString(R.string.the_camera)
        showHistoryDialog(host.activity, listOf(key to name), key, kind, link)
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
                    host.activity.getSharedPreferences("open_action", Context.MODE_PRIVATE).edit {
                        putInt("gps_rate", choices[index].hertz)
                    }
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

    fun chooseShootingMode(target: CameraLinks.Key, choices: List<ShootingMode>, actual: ShootingMode?) {
        AlertDialog.Builder(host.activity).setTitle(R.string.dashboard_mode_title)
            .setSingleChoiceItems(choices.map(::modeLabel).toTypedArray(), actual?.let(choices::indexOf) ?: -1) { dialog, index ->
                dialog.dismiss()
                if (choices[index] == actual) return@setSingleChoiceItems
                val sent = remoteBinder()?.requestMode(target, choices[index]) == true
                host.toast(host.activity.getString(if (sent) R.string.remote_queued else R.string.remote_not_sent))
            }.setNegativeButton(R.string.cancel, null).show()
    }

    fun configureDashboardOptions(view: RemoteDashboardView) {
        view.bindRecordingHaptics { showRecordingVibration(host.activity) }
        view.bindRecordingNotices { showRecordingNotices(host.activity) }
        val prefs = host.activity.getSharedPreferences("open_action", Context.MODE_PRIVATE)
        view.searchAfterRestart.isChecked = prefs.getBoolean(SearchStarter.AFTER_RESTART, false)
        view.searchAfterRestart.setOnCheckedChangeListener { _, checked ->
            prefs.edit { putBoolean(SearchStarter.AFTER_RESTART, checked) }
        }
        view.errorReports.isChecked = ErrorReports.enabled(host.activity)
        view.errorReports.setOnCheckedChangeListener { _, checked -> ErrorReports.set(host.activity, checked) }
        view.configureOptions(
            keepAwake = prefs.getBoolean("keep_awake", false),
            gestures = prefs.getBoolean("remote_gestures", false),
            onKeepAwake = { prefs.edit { putBoolean("keep_awake", it) } },
            onGestures = { prefs.edit { putBoolean("remote_gestures", it) } },
            onAppearance = { appearance.showOptions() },
        )
    }

    fun renderFirstRunGuide(view: RemoteDashboardView) {
        val seen = host.activity.getSharedPreferences("open_action", Context.MODE_PRIVATE).getInt("guide_seen", 0)
        val state = busy()
        view.renderGuide(FirstRunGuide.showOffer(seen, roster.rows.any { it.saved },
            state.foreground && view.isVisible, state.special, state.blocksFirstRunGuide()))
    }

    fun dismissFirstRunGuide(view: RemoteDashboardView) {
        host.activity.getSharedPreferences("open_action", Context.MODE_PRIVATE).edit {
            putInt("guide_seen", FirstRunGuide.VERSION)
        }
        renderFirstRunGuide(view)
    }

    fun showQuickGuide(view: RemoteDashboardView) {
        dismissFirstRunGuide(view)
        AlertDialog.Builder(host.activity).setTitle(R.string.guide_title)
            .setMessage(listOf(R.string.guide_pair, R.string.guide_capture, R.string.guide_location,
                R.string.guide_reconnect).joinToString("\n\n", transform = host.activity::getString))
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private val phoneLean = PhoneLean()
    private var phoneLeanDialog: PhoneLeanDialog? = null

    fun showPhoneLean() {
        phoneLeanDialog?.dismiss()
        phoneLeanDialog = PhoneLeanDialog(host.activity, phoneLean).also { it.show() }
    }

    fun resume() { phoneLeanDialog?.resume() }
    fun pause() { phoneLeanDialog?.pause() }
    fun dismiss() { phoneLeanDialog?.dismiss() }
}
