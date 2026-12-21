package dev.konraditurbe.osmosis.ui.main

import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.rsdk.GpsSyncState

internal class SessionLockBanner(
    private val host: MainHost,
    private val lockBanner: TextView,
    private val rescan: View,
    private val cameras: CameraListCoordinator,
    private val stream: RtmpCoordinator,
    showCameraRemote: () -> Unit,
) {
    init {
        // GPS sync (R-SDK) and the RTMP livestream start from a camera row's swipe menu. While either
        // holds the link, the lockout banner is its in-app STOP control (for GPS sync, the service
        // notification's Stop action is the other).
        lockBanner.setOnClickListener {
            when {
                GpsSyncState.locked -> {
                    showCameraRemote()
                }
                stream.holdsLink -> {
                    logLine("RTMP: stop requested (banner tapped).")
                    stream.stop()
                }
            }
        }
    }

    /**
     * Mirror whichever session holds the camera's BLE link into the UI: GPS sync (the service's state,
     * via GpsSyncState) or an RTMP livestream. Both get the same banner, amber while connecting and red
     * once live, and a locked selector until they end; tapping the banner stops either. They never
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
