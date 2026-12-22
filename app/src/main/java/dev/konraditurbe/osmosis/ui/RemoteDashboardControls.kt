package dev.konraditurbe.osmosis.ui

import dev.konraditurbe.osmosis.rsdk.GpsSyncState
import dev.konraditurbe.osmosis.rsdk.GpsSyncState.Phase
import dev.konraditurbe.osmosis.rsdk.SwitchAvailability
import dev.konraditurbe.osmosis.ui.RemoteDashboardControls.Inputs

internal enum class RemoteControl {
    SCAN, DISCONNECT, SHUTTER, STOP, QUICK_SWITCH, SLEEP, MODE, GPS_SETTINGS, GROUP_START, GROUP_STOP, TOUCH_GUARDED
}

internal enum class UnavailableReason {
    TOUCH_LOCKED, LIVESTREAM_HOLDS_LINK, NO_CAMERA, CONNECTING, RECONNECTING, LINK_NOT_READY,
    SLEEPING, MODEL_LACKS_FEATURE, NO_FRESH_STATUS, CAMERA_BUSY, RECORDING, PRE_RECORDING,
    SESSION_ACTIVE, SCAN_RUNNING, GPS_LINK_ACTIVE
}

internal fun reason(control: RemoteControl, inputs: Inputs): UnavailableReason? = with(inputs) {
    if (touchLocked) return UnavailableReason.TOUCH_LOCKED
    when (control) {
        RemoteControl.SCAN -> when {
            phase != Phase.STOPPED -> UnavailableReason.SESSION_ACTIVE
            scanning -> UnavailableReason.SCAN_RUNNING
            else -> null
        }
        RemoteControl.DISCONNECT -> if (phase == Phase.STOPPED) UnavailableReason.NO_CAMERA else null
        RemoteControl.GPS_SETTINGS -> if (phase != Phase.STOPPED) UnavailableReason.GPS_LINK_ACTIVE else null
        RemoteControl.STOP, RemoteControl.GROUP_START, RemoteControl.GROUP_STOP, RemoteControl.TOUCH_GUARDED -> null
        RemoteControl.SHUTTER, RemoteControl.QUICK_SWITCH, RemoteControl.SLEEP, RemoteControl.MODE -> when (phase) {
            Phase.STOPPED -> if (livestreamActive) UnavailableReason.LIVESTREAM_HOLDS_LINK else UnavailableReason.NO_CAMERA
            Phase.STARTING -> UnavailableReason.CONNECTING
            Phase.RECONNECTING -> UnavailableReason.RECONNECTING
            Phase.ACTIVE -> when {
                !controlReady -> UnavailableReason.LINK_NOT_READY
                control == RemoteControl.MODE -> when (modeSwitch) {
                    SwitchAvailability.AVAILABLE -> null
                    SwitchAvailability.NO_LINK -> UnavailableReason.LINK_NOT_READY
                    SwitchAvailability.SLEEPING -> UnavailableReason.SLEEPING
                    SwitchAvailability.MODEL_UNSUPPORTED -> UnavailableReason.MODEL_LACKS_FEATURE
                    SwitchAvailability.NO_FRESH_STATUS -> UnavailableReason.NO_FRESH_STATUS
                    SwitchAvailability.BUSY -> UnavailableReason.CAMERA_BUSY
                }
                control == RemoteControl.SHUTTER -> null
                telemetry.recording == true -> UnavailableReason.RECORDING
                telemetry.preRecording -> UnavailableReason.PRE_RECORDING
                control == RemoteControl.SLEEP && modeSwitch == SwitchAvailability.SLEEPING -> UnavailableReason.SLEEPING
                control == RemoteControl.SLEEP && modeSwitch == SwitchAvailability.NO_FRESH_STATUS -> UnavailableReason.NO_FRESH_STATUS
                control == RemoteControl.SLEEP && modeSwitch == SwitchAvailability.BUSY -> UnavailableReason.CAMERA_BUSY
                else -> null
            }
        }
    }
}

internal data class RemoteDashboardControls(
    val canScan: Boolean,
    val canDisconnect: Boolean,
    val canShutter: Boolean,
    val showExplicitStop: Boolean,
    val start: Boolean,
    val photoMode: Boolean,
    val recording: Boolean,
    val elapsedSeconds: Int?,
) {
    data class Inputs(
        val phase: Phase,
        val telemetry: GpsSyncState.RemoteStatus,
        val controlReady: Boolean,
        val scanning: Boolean,
        val touchLocked: Boolean,
        val modeSwitch: SwitchAvailability,
        val livestreamActive: Boolean,
    )

    companion object {
        fun from(inputs: Inputs): RemoteDashboardControls {
            val telemetry = inputs.telemetry
            val active = inputs.phase == Phase.ACTIVE && inputs.controlReady
            val recording = inputs.phase == Phase.ACTIVE && telemetry.recording == true
            val photo = !recording && telemetry.mode?.substringBefore('·')?.trim()?.equals("PHOTO", ignoreCase = true) == true
            return RemoteDashboardControls(
                canScan = reason(RemoteControl.SCAN, inputs) == null,
                canDisconnect = reason(RemoteControl.DISCONNECT, inputs) == null,
                canShutter = reason(RemoteControl.SHUTTER, inputs) == null,
                showExplicitStop = active && !photo && telemetry.recording == null,
                start = !recording,
                photoMode = photo,
                recording = recording,
                elapsedSeconds = telemetry.recordSeconds?.takeIf { recording },
            )
        }
    }
}
