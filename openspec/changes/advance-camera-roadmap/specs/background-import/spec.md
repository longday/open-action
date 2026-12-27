# Spec Delta

## Purpose

Keep selected originals recoverable when the user leaves Files or the camera network drops.

## ADDED Requirements

### Requirement: Visible background transfer
A user-started camera download SHALL continue across Home, screen lock and activity recreation, with one writer per item. An ongoing notification SHALL show filename, item position, byte progress when known, and pause or resume and cancel actions.

#### Scenario: Return without duplication
- **WHEN** a user returns through the progress notification during a multi-file import
- **THEN** Files shows the same queue and progress without another download or camera session

#### Scenario: Notifications unavailable
- **WHEN** Android denies notification permission
- **THEN** Files explains the visibility limit and retains controls without claiming notification access

### Requirement: Safe interruption and recovery
The app SHALL retain completed originals, keep incomplete items unpublished, and resume only matching work from a verified offset. Explicit cancellation and Close app MUST stop transfer activity and prevent automatic restart.

#### Scenario: Pause and resume
- **WHEN** the owner pauses and resumes a download
- **THEN** no further files begin while paused and the app continues the same queue without duplicate originals

#### Scenario: Connection or process loss
- **WHEN** the app regains access to the same camera after network loss or process death
- **THEN** it restores eligible work, validates source and partial identity, and restarts rather than appends if the server ignores Range
- **AND** it never resumes from a different camera with a matching filename

#### Scenario: Terminal action
- **WHEN** the owner cancels, closes the app or Android ends the allowed processing time
- **THEN** active I/O and transfer-owned networking stop, no partial becomes visible, and earlier results remain accessible

#### Scenario: Preparation requested
- **WHEN** an import for Prepare completes while the app is not visible
- **THEN** the app offers the completed originals once on return without launching a screen over another app
- **AND** ordinary downloads never enter Prepare automatically

#### Scenario: Aircraft safety
- **WHEN** a drone session would require an extended transfer lease
- **THEN** the app does not retain or reopen that lease silently in the background
