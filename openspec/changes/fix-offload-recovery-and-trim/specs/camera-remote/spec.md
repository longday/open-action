# Spec Delta

## Purpose

Keep the active camera shutter easy to reach without placing disconnect next to capture.

## ADDED Requirements

### Requirement: Prioritize capture on the connected remote
The connected remote SHALL place the shutter near the top with camera identity and status before secondary controls, not anchored to the bottom edge. Disconnect SHALL be a separate final action below secondary tools. The discovery screen and camera command semantics MUST remain unchanged.

#### Scenario: Open the connected remote
- **WHEN** the selected camera connects
- **THEN** the shutter is visible without scrolling, with shooting controls ahead of history, tilt, settings and help
- **AND** Disconnect is not adjacent to capture, highlight or stop, including on rotation and when recording status is unknown

### Requirement: Compact touch lock
The remote SHALL provide a compact accessible lock in the header, without a dedicated settings row, with a touch target of at least 48 dp, a localized label and an explicit unlock hint while locked.

#### Scenario: Prevent accidental commands
- **WHEN** the user holds the lock and then tries to operate the shutter
- **THEN** no command is issued, and holding the same reachable control again unlocks the remote without dropping the connection
