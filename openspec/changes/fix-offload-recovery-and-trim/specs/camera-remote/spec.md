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
The remote SHALL make confirmed recording distinct by text, color and the stop shape, preserving the shutter position across start and stop. It SHALL hide unavailable settings and keep the current format readable without presenting it as editable.

#### Scenario: Recording progresses
- **WHEN** the camera reports recording
- **THEN** show a prominent recording status, reported duration when available, stop, supported highlight, battery and remaining time without unavailable settings
- **AND** when the camera no longer confirms recording, do not synthesize elapsed time or claim it is still recording
