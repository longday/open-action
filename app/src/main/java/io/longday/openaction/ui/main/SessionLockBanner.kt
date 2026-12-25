package io.longday.openaction.ui.main

import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.longday.openaction.R
import io.longday.openaction.rsdk.GpsSyncState

internal class SessionLockBanner(
    private val host: MainHost,
    private val lockBanner: TextView,
    private val rescan: View,
    private val cameras: CameraListCoordinator,
    private val stream: RtmpCoordinator,
    showCameraRemote: () -> Unit,
    showStream: (io.longday.openaction.ui.CamRow) -> Unit,
) {
    init {
        lockBanner.setOnClickListener {
            when {
                GpsSyncState.locked -> {
                    showCameraRemote()
                }
                stream.holdsLink -> stream.rtmpRow?.let(showStream)
            }
        }
    }

    /**
     * Mirror whichever session holds the camera's BLE link into the UI: GPS sync (the service's state,
     * via GpsSyncState) or an RTMP livestream. Both get the same banner, amber while connecting and red
     * once live, and a locked selector until they end; tapping opens the session controls. They never
     * overlap: each refuses to start while the other holds the link.
     */
    fun render() {
        val gps = GpsSyncState.phase
        val gpsWho = GpsSyncState.selectedAddress?.let(cameras.saved::alias)
            ?: GpsSyncState.cameraName ?: host.activity.getString(R.string.the_camera)
        val streamWho = stream.rtmpRow?.let { it.name ?: it.mac } ?: host.activity.getString(R.string.the_camera)
        val banner: Pair<Int, String>? = when {
            gps == GpsSyncState.Phase.ACTIVE ->
                R.color.osmo_danger to host.activity.getString(R.string.gps_sync_active_banner, gpsWho)
            gps == GpsSyncState.Phase.RECONNECTING ->
                R.color.osmo_amber to host.activity.getString(R.string.dashboard_reconnecting)
            gps == GpsSyncState.Phase.STARTING ->
                R.color.osmo_amber to host.activity.getString(R.string.gps_sync_connecting_banner, gpsWho)
            stream.rtmpStreaming -> R.color.osmo_danger to host.activity.getString(R.string.rtmp_live_banner, streamWho, stream.rtmpHost) +
                if (stream.rtmpBattery in 0..100) "\n" + host.activity.getString(R.string.rtmp_battery, stream.rtmpBattery) else ""
            stream.rtmpBusy -> R.color.osmo_amber to host.activity.getString(R.string.rtmp_connecting_banner, streamWho, stream.rtmpStep)
            else -> null
        }
        if (banner != null) {
            lockBanner.setBackgroundColor(ContextCompat.getColor(host.activity, banner.first))
            lockBanner.text = banner.second
        }
        lockBanner.visibility = if (banner != null) View.VISIBLE else View.GONE
        // Lock camera selection + rescan while a session holds the BLE: rows dim and stop swiping, and a
        // tap on one gets the lockout toast from onCamRowClick (onCameraChosen hard-guards too). The
        // streaming camera's row stays bright, under its LIVE tag.
        val locked = banner != null
        cameras.lock(locked, if (stream.rtmpStreaming) stream.rtmpRow?.mac else null)
        rescan.apply { isEnabled = !locked; alpha = if (locked) 0.4f else 1f }
    }
}
