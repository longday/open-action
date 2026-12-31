# camera-library Specification

## Purpose

My cameras lets users inspect saved cameras and recover individual connections without interrupting work on another camera.

## Requirements

### Requirement: Nonblocking launch failure feedback
An unsuccessful initial automatic connection to a saved camera SHALL leave a localized disconnected status and a recovery action on its card, without a modal dialog, navigation, changes to launch preferences or loss of dated readings. The retry icon MUST explain the failure and action through its tooltip and camera-specific accessible label.

#### Scenario: Independent cameras
- **WHEN** two cameras with the same name fail to connect at launch and the user reorders them
- **THEN** each failure stays with its camera and both cards and their history actions remain usable
- **AND** recovering one camera leaves the other failure visible

#### Scenario: Another screen is open
- **WHEN** a launch attempt fails while the user is in settings and the activity is recreated
- **THEN** settings remains usable and returning to My cameras shows the failure without another automatic attempt

#### Scenario: Other failure paths
- **WHEN** a manual connection fails, an established link drops or Bluetooth is unavailable before launch attempts start
- **THEN** existing feedback for that case remains unchanged and no new launch failure appears on a card

### Requirement: Explicit addressed recovery
A failed card SHALL offer one accessible recovery action for that camera: Try to wake while eligible after a recent sleep request, otherwise Retry connection. The app MUST NOT infer sleep from silence, send an unsolicited wake or initiate a file transfer.

#### Scenario: Recent sleep request
- **WHEN** a failed camera is eligible for wake
- **THEN** the card offers Try to wake without claiming the camera is asleep
- **AND** only an explicit tap invokes the existing guarded wake flow for that camera

#### Scenario: Eligibility expires
- **WHEN** wake eligibility expires on a visible card
- **THEN** Retry connection replaces Try to wake and a stale wake tap sends neither command

#### Scenario: Retry without a recent sleep request
- **WHEN** the user taps Retry connection twice while the first attempt is starting
- **THEN** at most one manual connection starts for that address without disconnecting another camera

#### Scenario: Stale failure
- **WHEN** the camera starts a replacement connection, connects, is forgotten or has launch reconnect disabled
- **THEN** its previous recovery action disappears and late results from the obsolete attempt cannot restore it
