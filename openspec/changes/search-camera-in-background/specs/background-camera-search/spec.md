# Spec Delta

## Purpose
Connect Remote to a camera that is switched on while the phone is locked or shows another app.

## ADDED Requirements

### Requirement: Search without a screen
While the app is not on screen, it SHALL look for cameras with Auto-connect that connected to Remote before, and SHALL connect Remote to the first one that answers. The search MUST end 12 hours after the last connection or after the owner left the app, and when the app returns to the screen.

#### Scenario: Camera switched on with the phone locked
- **WHEN** the owner locks the phone and then switches the camera on
- **THEN** Remote connects without unlocking the phone and sends the location

#### Scenario: Camera switched off and on again
- **WHEN** a camera connected in the background is switched off
- **THEN** the search starts again for 12 hours

### Requirement: Owner's decisions stay in force
The search MUST NOT look for a camera that the owner disconnected or sent to sleep, and MUST NOT take a camera that Files, an export or a stream uses. Closing the app from its menu SHALL end the search.

#### Scenario: Disconnected by the owner
- **WHEN** the owner disconnects the camera and leaves the app
- **THEN** no search starts

#### Scenario: Stopped from the notification
- **WHEN** the owner taps Stop searching
- **THEN** the search and its notification end until the owner leaves the app again

### Requirement: Limited checks
A switched-off camera advertises like a working one, so the app SHALL confirm that it answers before connecting Remote. It MUST check a camera at most once in 20 seconds, and at most once a minute after the first 30 minutes.

#### Scenario: Camera stays off nearby
- **WHEN** a switched-off camera is in range for hours
- **THEN** the app checks it once a minute and shows no connection
