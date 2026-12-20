# Spec Delta

## Purpose

Defines how the remote dashboard decides whether each camera control can be used and how it tells the user why a control cannot be used right now, so that no control is ever a silent dead end.

## ADDED Requirements

### Requirement: Single reason per unavailable control
For each dashboard control, the app SHALL determine either that the control is available or exactly one reason it is unavailable, from the session phase, camera telemetry, link readiness, touch-lock state and camera model. A control is enabled if and only if it has no reason.

#### Scenario: Available control has no reason
- **WHEN** the session is active, the R-SDK link is ready, the touch lock is off, and the camera is not recording
- **THEN** the shutter and quick switch controls have no unavailability reason

#### Scenario: Enabled state follows the reason
- **WHEN** any control is evaluated for any combination of session phase, telemetry, link readiness, scanning and touch-lock state
- **THEN** the control is enabled exactly when its reason is absent

### Requirement: Reason precedence
When more than one condition makes a control unavailable, the app SHALL report the first applicable reason in this order: touch lock, livestream holding the link, session phase (no camera, connecting, reconnecting), R-SDK link not ready, camera sleeping, camera model lacks the feature, camera state (no fresh status, then recording, pre-recording, busy or streaming), then control-specific causes.

#### Scenario: Touch lock wins
- **WHEN** the touch lock is on and no camera is connected
- **THEN** the scan control reports the touch-lock reason, not a session reason

#### Scenario: Link state wins over camera state
- **WHEN** the session is active but the R-SDK link is not ready while the last telemetry says the camera is recording
- **THEN** quick switch reports the link-not-ready reason, not the recording reason

### Requirement: Session and recording reasons
Scan SHALL be unavailable with a session-active reason while a camera session exists, then a scan-running reason while scanning. Disconnect SHALL be unavailable with a no-camera reason when no session exists. Shutter SHALL be unavailable with no-camera, connecting, reconnecting or link-not-ready reasons. Quick switch and its long-press sleep action SHALL add recording and pre-recording reasons to those.

#### Scenario: Recording blocks quick switch
- **WHEN** the link is ready and the camera reports it is recording
- **THEN** quick switch is unavailable with the recording reason

#### Scenario: Pre-recording blocks quick switch
- **WHEN** the link is ready and the camera reports pre-recording
- **THEN** quick switch is unavailable with the pre-recording reason

#### Scenario: Connecting shutter
- **WHEN** the session is starting and the link is not ready
- **THEN** the shutter is unavailable with the connecting reason

#### Scenario: GPS rate while connected
- **WHEN** a camera session is active
- **THEN** the GPS transmission control is unavailable with the disconnect-first reason

#### Scenario: Scan while session active
- **WHEN** the session phase is not stopped
- **THEN** the scan control is unavailable with the session-active reason

#### Scenario: Scan while scanning
- **WHEN** no session exists and a scan is already running
- **THEN** the scan control is unavailable with the scan-running reason

### Requirement: Livestream holds the camera link
While the app's own livestream (RTMP) session is starting or running, no remote session can exist because the livestream owns the camera's Bluetooth link. In that state the shutter, quick switch and shooting-mode controls SHALL be unavailable with a reason saying a livestream holds the link and must be stopped first, instead of a generic no-camera reason. Scan and camera-card behavior SHALL be unchanged.

#### Scenario: Shutter during livestream
- **WHEN** no remote session exists and a livestream is running
- **THEN** the shutter is unavailable with the livestream-holds-link reason, not the no-camera reason

#### Scenario: Livestream still connecting
- **WHEN** no remote session exists and a livestream is starting up
- **THEN** quick switch and the shooting-mode control report the livestream-holds-link reason

#### Scenario: Touch lock still first
- **WHEN** a livestream is running and the touch lock is on
- **THEN** the shutter reports the touch-lock reason

#### Scenario: Scan and cards keep their behavior
- **WHEN** a livestream is running and no remote session exists
- **THEN** scan stays available and tapping a camera card still asks the user to confirm stopping the livestream before connecting

#### Scenario: No livestream
- **WHEN** no remote session exists and no livestream is running
- **THEN** the shutter reports the no-camera reason

### Requirement: Shooting-mode reasons
The shooting-mode control SHALL be unavailable with a no-camera or link-not-ready reason when no ready link exists, then a camera-sleeping reason after a sleep request, then a model-lacks-feature reason when the model has no selectable modes, then a no-fresh-status reason when the camera status is missing or stale, then a camera-busy reason when the status reports a busy or streaming state.

#### Scenario: Model without mode switching
- **WHEN** the connected camera model has no selectable shooting modes
- **THEN** the shooting-mode control is unavailable with the model-lacks-feature reason, however fresh the camera status is

#### Scenario: Busy or streaming camera
- **WHEN** the camera status is fresh and reports a busy or streaming state
- **THEN** the shooting-mode control is unavailable with the camera-busy reason

#### Scenario: Stale status
- **WHEN** the link is ready, the model supports mode switching, and no camera status has arrived within the freshness window
- **THEN** the shooting-mode control is unavailable with the no-fresh-status reason

#### Scenario: Sleep just requested
- **WHEN** the user has just asked the camera to sleep and the camera has not yet gone away
- **THEN** the shooting-mode control is unavailable with the camera-sleeping reason

### Requirement: Existing availability rules are preserved
The app SHALL keep every dashboard control enabled in exactly the states where it is enabled today and disabled in exactly the states where it is disabled today. Introducing reasons changes how unavailability is communicated, not which states are available.

#### Scenario: Shutter enabling unchanged
- **WHEN** the session is active, the link is ready and the touch lock is off
- **THEN** the shutter is enabled whether the camera is idle, recording, in photo mode, or reporting no recording state

#### Scenario: Mode switch gating unchanged
- **WHEN** the link is ready, the model supports mode switching, the status is fresh and not busy, and no sleep was just requested
- **THEN** the shooting-mode control is enabled

### Requirement: Explanation on tap and long-press
When a user taps or long-presses an unavailable control, the app SHALL show a short message in the user's language that states its reason, and SHALL NOT perform the control's action. For quick switch, a long-press while unavailable explains the reason and does not request sleep.

#### Scenario: Tap on unavailable control
- **WHEN** the user taps the shooting-mode control while it is unavailable because the camera is busy
- **THEN** a message naming that reason is shown and no mode dialog opens

#### Scenario: Long-press on unavailable quick switch
- **WHEN** the user long-presses quick switch while the camera is recording
- **THEN** a message naming the recording reason is shown and no sleep confirmation or sleep command is issued

#### Scenario: Available control unchanged
- **WHEN** the user taps a control that is available
- **THEN** its normal action runs and no unavailability message is shown

### Requirement: Touch-locked controls explain the lock
While the touch lock is on, every dashboard control other than the lock control itself SHALL respond to a tap or long-press with the touch-lock message instead of ignoring the touch.

#### Scenario: Camera card while locked
- **WHEN** the touch lock is on and the user taps a camera card
- **THEN** a message explains that controls are locked and how to unlock, and no connection is attempted

#### Scenario: Unlock control still works
- **WHEN** the touch lock is on and the user long-presses the lock control
- **THEN** the lock is released

### Requirement: Unavailable controls look unavailable
An unavailable control SHALL be visibly dimmed and SHALL expose its reason to accessibility services as state text. When it becomes available again, the dimming and state text SHALL be removed.

#### Scenario: Dimmed while unavailable
- **WHEN** a control has an unavailability reason
- **THEN** it is drawn dimmed and its state description is that reason

#### Scenario: Restored when available
- **WHEN** the condition behind the reason clears and the dashboard re-renders
- **THEN** the control is drawn at full strength and has no state description

### Requirement: Localized reason messages
Every unavailability reason message SHALL have a translation for each supported locale (English, German, Spanish, Russian, Ukrainian, Simplified Chinese) and SHALL NOT rely on suppressed missing-translation lint.

#### Scenario: Lint finds all locales
- **WHEN** the Android lint task runs
- **THEN** it reports no missing-translation issue for any reason message
