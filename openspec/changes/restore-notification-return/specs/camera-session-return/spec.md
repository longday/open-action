# Spec Delta

## Purpose

Allow a user to return to Open Action without interrupting a camera session or losing work in another screen.

## ADDED Requirements

### Requirement: Return from the connection notification
Tapping the notification body SHALL bring the existing Open Action task forward without duplicating the task, changing camera selection, connecting, disconnecting or changing recording state.

#### Scenario: Return to the remote
- **WHEN** the user taps the notification from Home, another app or the lock screen and unlocks if required
- **THEN** the existing remote returns with the same selected camera and no replayed commands

#### Scenario: Editing a video
- **WHEN** the user taps the notification with the editor on top of the background task
- **THEN** the existing editor and its pending work remain intact

#### Scenario: Intentional disconnect
- **WHEN** the user chooses Disconnect All instead of tapping the notification body
- **THEN** the service disconnects all cameras as before

### Requirement: Restore actual link state
The remote SHALL show the current per-camera phase on return and distinguish fresh readings from historical ones. Backgrounding alone SHALL NOT request disconnection.

#### Scenario: Link stays active
- **WHEN** the user returns via launcher or notification while the camera remains connected
- **THEN** the active session is reused and the remote reflects current battery, storage and recording observations as they arrive

#### Scenario: Link drops in the background
- **WHEN** the user returns during a real link interruption
- **THEN** the remote shows disconnected or reconnecting according to the existing bounded recovery policy and does not present stale data as live
