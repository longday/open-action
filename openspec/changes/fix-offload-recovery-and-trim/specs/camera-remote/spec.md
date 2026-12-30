# Spec Delta

## Purpose

Keep the active camera shutter easy to reach without placing disconnect next to capture.

## ADDED Requirements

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
