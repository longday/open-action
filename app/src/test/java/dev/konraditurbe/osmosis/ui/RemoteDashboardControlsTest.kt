package dev.konraditurbe.osmosis.ui

import dev.konraditurbe.osmosis.rsdk.GpsSyncState
import dev.konraditurbe.osmosis.rsdk.GpsSyncState.Phase
import org.junit.Assert.*
import org.junit.Test

class RemoteDashboardControlsTest {
    @Test fun emptyAndConnectingScreensDoNotExposeCameraCommands() {
        val state = GpsSyncState.RemoteStatus()
        val empty = RemoteDashboardControls.from(Phase.STOPPED, state, false, false)
        assertTrue(empty.canScan)
        assertFalse(empty.canShutter || empty.canDisconnect)
        assertFalse(RemoteDashboardControls.from(Phase.STOPPED, state, false, true).canScan)
        val connecting = RemoteDashboardControls.from(Phase.STARTING, state, false, false)
        assertTrue(connecting.canDisconnect)
        assertFalse(connecting.canScan || connecting.canShutter)
    }
    @Test fun cameraTelemetryControlsTheShutterWithoutInventingARecording() {
        fun state(recording: Boolean?) = RemoteDashboardControls.from(
            Phase.ACTIVE, GpsSyncState.RemoteStatus("VIDEO · 4K50", recording), true, false)
        assertTrue(state(false).canShutter && state(false).start)
        assertTrue(state(true).canShutter && !state(true).start)
        assertTrue(state(null).showExplicitStop)
        assertFalse(state(false).showExplicitStop)
    }
    @Test fun photoModeUsesShutterAndBindingLossDisablesIt() {
        val photo = GpsSyncState.RemoteStatus("PHOTO · 12MP")
        val connected = RemoteDashboardControls.from(Phase.ACTIVE, photo, true, false)
        assertTrue(connected.photoMode && connected.canShutter)
        assertFalse(connected.showExplicitStop)
        assertFalse(RemoteDashboardControls.from(Phase.ACTIVE, photo, false, false).canShutter)
    }
}
