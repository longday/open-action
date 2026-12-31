# camera-remote Specification

## Purpose

Defines how the remote dashboard decides whether each camera control can be used and how it tells the user why a control cannot be used right now, so that no control is ever a silent dead end.

## Requirements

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

### Requirement: Current capture resolution
The remote SHALL retain a confirmed resolution for a compatible partial update of the same camera, session and shooting configuration. New explicit settings take precedence. It MUST NOT infer resolution from frame rate alone.

#### Scenario: Partial video update
- **WHEN** the camera reports 4K48 HS and then only 48 fps and HS for that configuration
- **THEN** the dashboard still identifies 4K, 48 fps and HS without repeating fields

#### Scenario: Source changes
- **WHEN** the session, camera or shooting configuration changes, or a new resolution arrives
- **THEN** old details are discarded and only currently supported information is shown

### Requirement: Readable localized dashboard
The dashboard SHALL display complete control labels in supported locales without obscuring actions or reducing touch targets.

#### Scenario: Long labels on a narrow phone
- **WHEN** the dashboard is displayed in Russian or German at 360 dp width and after rotation, at normal and enlarged font size
- **THEN** controls and status labels remain readable without clipping or overlap, and all actions remain reachable

### Requirement: Shutter indicates the capture action
The dashboard SHALL show the existing localized shutter action in a fixed circular ring with a visible gap around its center. It SHALL retain the 76 dp target, press feedback and availability rules in either theme.

#### Scenario: Start video
- **WHEN** the shutter offers video start
- **THEN** its center is a red disk

#### Scenario: Stop video
- **WHEN** the shutter offers stop
- **THEN** its center is a smaller red square with rounded corners

#### Scenario: Take a photo
- **WHEN** the shutter offers a still capture
- **THEN** its center is a light disk distinguishable from the surrounding gap

### Requirement: Prioritize capture on the connected remote
The connected remote SHALL center the shutter horizontally and vertically in the initial visible viewport in both orientations, keeping camera identity and status before secondary controls. Disconnect SHALL be a separate final action below secondary tools. The discovery screen and camera command semantics MUST remain unchanged.

#### Scenario: Open the connected remote
- **WHEN** the selected camera connects
- **THEN** the shutter is visible without scrolling, with shooting controls ahead of history, tilt, settings and help
- **AND** Disconnect is not adjacent to capture, highlight or stop, including on rotation and when recording status is unknown

### Requirement: Compact touch lock
The remote SHALL provide a compact accessible lock in the header, without a dedicated settings row, with a touch target of at least 48 dp, a localized label and an explicit unlock hint while locked.

#### Scenario: Prevent accidental commands
- **WHEN** the user holds the lock and then tries to operate the shutter
- **THEN** no command is issued, and holding the same reachable control again unlocks the remote without dropping the connection

### Requirement: Direct remote actions
The battery and Capture Settings tiles SHALL visibly indicate their actions, respect touch lock and expose localized accessibility labels. Secondary preferences SHALL be available inline without a modal remote settings screen.

#### Scenario: Inspect or change the selected camera
- **WHEN** the user taps either battery tile or Capture Settings
- **THEN** the former opens battery history and the latter opens mode selection or explains why mode changes are unavailable

#### Scenario: Change remote preferences
- **WHEN** the user toggles keep-awake or gestures and opens appearance settings
- **THEN** the toggle takes effect immediately and remains set after returning and relaunching

### Requirement: Focus on recording
The remote SHALL make confirmed recording distinct by text, color and the stop shape, preserving the shutter position across start and stop. Settings and actions that recording makes unavailable SHALL stay in place, blocked with a reason, so that starting or stopping does not move the screen.

#### Scenario: Recording progresses
- **WHEN** the camera reports recording
- **THEN** show a prominent recording status, reported duration when available, stop, supported highlight, battery and remaining time
- **AND** highlight and stop appear in their own slots beside the shutter, and the timer always has its line, so no element changes its size or position
- **AND** when the camera no longer confirms recording, do not synthesize elapsed time or claim it is still recording

### Requirement: Local names for saved cameras
The remote SHALL allow renaming a saved camera from its management menu. A local name MUST NOT alter camera identity, BLE or Wi-Fi settings.

#### Scenario: Rename, refresh and reset
- **WHEN** a user saves a nonblank name, scans again and reopens the app
- **THEN** the same camera retains its name across the remote, file selector, battery history and shortcut
- **AND** cancelling or entering whitespace does not replace the name, and resetting restores the device label

### Requirement: Visible sleep action
The connected remote SHALL provide a separate sleep action near Disconnect, not a hidden Quick Switch gesture. It MUST retain confirmation and reject locked, stale, recording and pre-recording commands.

#### Scenario: Put a camera to sleep
- **WHEN** the user selects Sleep camera and cancels
- **THEN** the camera remains connected and no command is sent
- **AND** confirmed recording blocks the sleep action

### Requirement: Show launch reconnect selection
Saved camera cards SHALL distinguish launch reconnect selection from the current connection and scan status.

#### Scenario: Toggle launch reconnect
- **WHEN** a user enables launch reconnect for a saved camera
- **THEN** its card immediately identifies that selection, including after a cold start
- **AND** the indicator disappears when the setting is disabled

### Requirement: Inspect free SD space
Tapping the SD free-space tile SHALL show the selected camera's measured free space in MB over the chosen window. It MUST respect touch lock, exclude missing samples and never substitute battery readings or another camera's data.

#### Scenario: Inspect storage statistics
- **WHEN** measurements are available for the chosen window
- **THEN** show the latest value and time and, with multiple samples, the change from the first reading and the minimum and maximum
- **AND** report an empty period instead of inventing observations

### Requirement: Discoverable controls and full-width camera cards
The dashboard SHALL use a chevron for detail and settings actions, a separate accessible menu on saved cameras and full-width rows. Direct commands MUST remain visually distinct from navigation.

#### Scenario: Last known readings
- **WHEN** a saved camera disconnects or the app restarts
- **THEN** its card shows a muted offline label, dated last known battery, free space, mode, format and other measurements or a no-data label
- **AND** partial reconnects refresh only received fields, never enable commands from cached data, and never restore recording or advance a timer
- **AND** forgetting a camera removes its measurements, independent of card order

### Requirement: Manual media transfer only
Opening Camera files SHALL list media without importing originals or offering an automatic import setting. Existing manual downloads and their recovery MUST remain available.

#### Scenario: Upgrade with legacy import enabled
- **WHEN** the user opens the gallery after upgrading with automatic import previously enabled
- **THEN** no automatic copy starts, and existing files remain untouched
