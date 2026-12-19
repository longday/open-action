package dev.konraditurbe.osmosis.ui

import dev.konraditurbe.osmosis.rsdk.GpsSyncState

internal data class RemoteDashboardControls(
    val canScan: Boolean,
    val canDisconnect: Boolean,
    val canShutter: Boolean,
    val showExplicitStop: Boolean,
    val start: Boolean,
    val photoMode: Boolean,
) {
    companion object {
        fun from(phase: GpsSyncState.Phase, telemetry: GpsSyncState.RemoteStatus, controlReady: Boolean, scanning: Boolean):
            RemoteDashboardControls {
            val active = phase == GpsSyncState.Phase.ACTIVE && controlReady
            val photo = telemetry.mode?.substringBefore('·')?.trim()?.equals("PHOTO", ignoreCase = true) == true
            return RemoteDashboardControls(
                canScan = phase == GpsSyncState.Phase.STOPPED && !scanning,
                canDisconnect = phase != GpsSyncState.Phase.STOPPED,
                canShutter = active,
                showExplicitStop = active && !photo && telemetry.recording == null,
                start = photo || telemetry.recording != true,
                photoMode = photo,
            )
        }
    }
}
