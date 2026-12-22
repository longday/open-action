package dev.konraditurbe.osmosis.ui.main

import androidx.appcompat.app.AlertDialog
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.rsdk.CameraLinks
import dev.konraditurbe.osmosis.rsdk.GpsService
import dev.konraditurbe.osmosis.rsdk.RecordingGroup
import dev.konraditurbe.osmosis.ui.RemoteDashboardView
import dev.konraditurbe.osmosis.ui.RemoteGestures

internal class RemoteDashboardActions(
    private val host: MainHost,
    private val currentRemote: () -> GpsService.RemoteBinder?,
) {
    // A confirmation dialog can outlive the service binding that rendered it.
    private val remote get() = currentRemote()
    fun bind(
        view: RemoteDashboardView,
        selection: String?,
        target: CameraLinks.Key?,
        groupTargets: List<RecordingGroup.Target>,
    ) {
        view.onDisconnect = {
            if (selection != null && remote?.disconnectSelected(selection) != true) {
                host.toast(host.activity.getString(R.string.remote_not_sent))
            }
        }
        // Capture the rendered generation, not whichever link happens to be current when tapped.
        view.onShutter = { start ->
            val sent = target != null && remote?.request(target, start) == true
            host.toast(host.activity.getString(if (sent) R.string.remote_queued else R.string.remote_not_sent))
        }
        view.renderGroup(groupTargets.size > 1)
        view.onGroup = { start ->
            val results = remote?.requestGroup(groupTargets, start)
            val message = results?.joinToString("\n") { (camera, outcome) ->
                val label = when (outcome) {
                    RecordingGroup.Outcome.QUEUED -> R.string.dashboard_group_queued
                    RecordingGroup.Outcome.UNAVAILABLE -> R.string.dashboard_group_unavailable
                    RecordingGroup.Outcome.MODE -> R.string.dashboard_group_video_only
                    RecordingGroup.Outcome.NOT_QUEUED -> R.string.remote_not_sent
                }
                host.activity.getString(R.string.dashboard_group_row, camera, host.activity.getString(label))
            }
            if (message.isNullOrBlank()) host.toast(host.activity.getString(R.string.remote_not_sent))
            else AlertDialog.Builder(host.activity).setTitle(if (start) R.string.dashboard_group_start else R.string.dashboard_group_stop)
                .setMessage(message).setPositiveButton(android.R.string.ok, null).show()
        }
        fun quickSwitch() {
            val sent = target != null && remote?.requestQuickSwitch(target) == true
            val message = if (sent) host.activity.getString(
                R.string.remote_qs_requested, host.activity.getString(R.string.dashboard_shooting_details)
            ) else host.activity.getString(R.string.remote_not_sent)
            host.toast(message)
        }
        view.onQuickSwitch = ::quickSwitch
        view.onGesture = gesture@{ action ->
            val current = target ?: return@gesture
            if (view.controlsLocked || !view.gesturesEnabled) return@gesture
            val sent = when (action) {
                RemoteGestures.Action.START -> remote?.requestGestureRecording(current, true)
                RemoteGestures.Action.STOP -> remote?.requestGestureRecording(current, false)
                RemoteGestures.Action.QUICK_SWITCH -> return@gesture quickSwitch()
            }
            host.toast(host.activity.getString(if (sent == true) R.string.dashboard_group_queued else R.string.remote_not_sent))
        }
        view.onHighlight = {
            val sent = target != null && remote?.requestHighlight(target) == true
            host.toast(host.activity.getString(if (sent) R.string.dashboard_highlight_dispatched else R.string.remote_not_sent))
            view.renderHighlight(remote?.canRequestHighlight(target) == true)
        }
        view.onSleep = sleep@{
            val current = target ?: return@sleep
            AlertDialog.Builder(host.activity)
                .setTitle(R.string.dashboard_sleep_title)
                .setMessage(R.string.dashboard_sleep_confirm)
                .setPositiveButton(R.string.dashboard_sleep_title) { _, _ ->
                    val sent = remote?.requestSleep(current) == true
                    host.toast(host.activity.getString(if (sent) R.string.remote_sleep_requested else R.string.remote_not_sent))
                }
                .setNegativeButton(R.string.cancel, null).show()
        }
    }
}
