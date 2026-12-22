package dev.konraditurbe.osmosis.ui

import dev.konraditurbe.osmosis.rsdk.GpsSyncState
import dev.konraditurbe.osmosis.rsdk.GpsSyncState.Phase
import dev.konraditurbe.osmosis.rsdk.SwitchAvailability
import dev.konraditurbe.osmosis.ui.RemoteControl.*
import dev.konraditurbe.osmosis.ui.RemoteDashboardControls.Inputs
import dev.konraditurbe.osmosis.ui.UnavailableReason.*
import org.junit.Assert.*
import org.junit.Test

class RemoteDashboardControlsTest {
    private val active = Inputs(Phase.ACTIVE, GpsSyncState.RemoteStatus(), true, false, false,
        SwitchAvailability.AVAILABLE, false)
    private val stopped = active.copy(phase = Phase.STOPPED, controlReady = false, modeSwitch = SwitchAvailability.NO_LINK)

    @Test fun phaseAndLivestreamReasonsApplyOnlyToControlsThatNeedTheCamera() {
        val live = stopped.copy(livestreamActive = true)
        for (control in listOf(SHUTTER, QUICK_SWITCH, SLEEP, MODE)) {
            assertEquals(NO_CAMERA, reason(control, stopped))
            assertEquals(LIVESTREAM_HOLDS_LINK, reason(control, live))
            assertEquals(CONNECTING, reason(control, live.copy(phase = Phase.STARTING)))
            assertEquals(RECONNECTING, reason(control, stopped.copy(phase = Phase.RECONNECTING)))
            assertEquals(LINK_NOT_READY, reason(control, active.copy(controlReady = false)))
            assertNull(reason(control, active.copy(livestreamActive = true)))
        }
        assertNull(reason(SCAN, live))
        assertNull(reason(GPS_SETTINGS, live))
        assertEquals(NO_CAMERA, reason(DISCONNECT, live))
        assertEquals(SCAN_RUNNING, reason(SCAN, live.copy(scanning = true)))
        for (phase in listOf(Phase.STARTING, Phase.RECONNECTING, Phase.ACTIVE)) {
            val session = active.copy(phase = phase, scanning = true)
            assertEquals(SESSION_ACTIVE, reason(SCAN, session))
            assertEquals(GPS_LINK_ACTIVE, reason(GPS_SETTINGS, session))
            assertNull(reason(DISCONNECT, session))
        }
        for (control in RemoteControl.entries) {
            assertEquals(TOUCH_LOCKED, reason(control, stopped.copy(touchLocked = true)))
            assertEquals(TOUCH_LOCKED, reason(control, live.copy(touchLocked = true)))
        }
    }

    @Test fun sleepRequiresIdleTelemetryAndNoOutstandingRequest() {
        assertEquals(NO_FRESH_STATUS, reason(SLEEP, active.copy(modeSwitch = SwitchAvailability.NO_FRESH_STATUS)))
        assertEquals(CAMERA_BUSY, reason(SLEEP, active.copy(modeSwitch = SwitchAvailability.BUSY)))
        assertEquals(SLEEPING, reason(SLEEP, active.copy(modeSwitch = SwitchAvailability.SLEEPING)))
    }

    @Test fun quickSwitchAndSleepRejectRecordingAndPreRecording() {
        val recording = active.copy(telemetry = GpsSyncState.RemoteStatus(recording = true, preRecording = true))
        for (control in listOf(QUICK_SWITCH, SLEEP)) {
            assertEquals(LINK_NOT_READY, reason(control, recording.copy(controlReady = false)))
            assertEquals(RECORDING, reason(control, recording))
            assertEquals(PRE_RECORDING, reason(control, active.copy(telemetry = GpsSyncState.RemoteStatus(preRecording = true))))
            assertNull(reason(control, active))
            assertNull(reason(control, active.copy(telemetry = GpsSyncState.RemoteStatus(recording = false))))
        }
    }

    @Test fun modeReportsBinderReason() {
        for ((availability, expected) in mapOf(
            SwitchAvailability.NO_LINK to LINK_NOT_READY, SwitchAvailability.SLEEPING to SLEEPING,
            SwitchAvailability.MODEL_UNSUPPORTED to MODEL_LACKS_FEATURE, SwitchAvailability.NO_FRESH_STATUS to NO_FRESH_STATUS,
            SwitchAvailability.BUSY to CAMERA_BUSY, SwitchAvailability.AVAILABLE to null,
        )) assertEquals(expected, reason(MODE, active.copy(modeSwitch = availability)))
    }

    @Test fun reasonsPreserveEveryControlGate() {
        val flags = listOf(false, true)
        for (phase in Phase.entries) for (ready in flags) for (scanning in flags)
        for (recording in listOf(null, true, false)) for (pre in flags) for (locked in flags)
        for (mode in SwitchAvailability.entries) for (live in flags) {
            val telemetry = GpsSyncState.RemoteStatus(recording = recording, preRecording = pre)
            val inputs = Inputs(phase, telemetry, ready, scanning, locked, mode, live)
            val controls = RemoteDashboardControls.from(inputs)
            val connected = phase == Phase.ACTIVE && ready
            val session = phase != Phase.STOPPED
            assertEquals(connected && recording == null, controls.showExplicitStop)
            for (control in RemoteControl.entries) {
                val enabled = !locked && when (control) {
                    SCAN -> !session && !scanning
                    DISCONNECT -> session
                    GPS_SETTINGS -> !session
                    SHUTTER -> connected
                    QUICK_SWITCH -> connected && recording != true && !pre
                    SLEEP -> connected && recording != true && !pre &&
                        mode != SwitchAvailability.NO_FRESH_STATUS && mode != SwitchAvailability.SLEEPING &&
                        mode != SwitchAvailability.BUSY
                    MODE -> connected && mode == SwitchAvailability.AVAILABLE
                    STOP, GROUP_START, GROUP_STOP, TOUCH_GUARDED -> true
                }
                assertEquals(control.name, enabled, reason(control, inputs) == null)
                when (control) {
                    SCAN -> assertEquals(enabled, controls.canScan)
                    DISCONNECT -> assertEquals(enabled, controls.canDisconnect)
                    SHUTTER -> assertEquals(enabled, controls.canShutter)
                    else -> Unit
                }
            }
        }
    }
    @Test fun cameraTelemetryControlsTheShutterWithoutInventingARecording() {
        fun state(recording: Boolean?) = RemoteDashboardControls.from(
            active.copy(telemetry = GpsSyncState.RemoteStatus("VIDEO · 4K50", recording)))
        assertTrue(state(false).canShutter && state(false).start)
        assertTrue(state(true).canShutter && !state(true).start)
        assertTrue(state(null).showExplicitStop)
        assertFalse(state(false).showExplicitStop)
    }
    @Test fun elapsedTimeRequiresCurrentCameraConfirmationEvenWhileLocked() {
        val status = GpsSyncState.RemoteStatus("VIDEO", true, recordSeconds = 83)
        val locked = RemoteDashboardControls.from(active.copy(telemetry = status, touchLocked = true))
        assertTrue(locked.recording)
        assertEquals(83, locked.elapsedSeconds)
        assertFalse(locked.canShutter)
        val noTimer = RemoteDashboardControls.from(active.copy(telemetry = status.copy(recordSeconds = null)))
        assertTrue(noTimer.recording)
        assertNull(noTimer.elapsedSeconds)
        for (inputs in listOf(
            active.copy(telemetry = status.copy(recording = false)),
            active.copy(telemetry = status.copy(recording = null)),
            active.copy(telemetry = status, phase = Phase.RECONNECTING),
        )) {
            val controls = RemoteDashboardControls.from(inputs)
            assertFalse(controls.recording)
            assertNull(controls.elapsedSeconds)
        }
    }

    @Test fun photoModeUsesShutterAndBindingLossDisablesIt() {
        val photo = GpsSyncState.RemoteStatus("PHOTO · 12MP")
        val connected = RemoteDashboardControls.from(active.copy(telemetry = photo))
        assertTrue(connected.photoMode && connected.canShutter)
        assertFalse(connected.showExplicitStop)
        assertFalse(RemoteDashboardControls.from(active.copy(telemetry = photo, controlReady = false)).canShutter)
    }
}
