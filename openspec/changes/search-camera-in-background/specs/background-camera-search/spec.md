# Spec Delta

## Purpose
Connect Remote to a camera that is switched on while the phone is locked or shows another app.

## ADDED Requirements

### Requirement: Search without a screen
While the app is not on screen, it SHALL look for cameras with Auto-connect that connected to Remote before, and SHALL connect Remote to the first one that answers. The search MUST NOT end by itself. The app looks for cameras itself while it is on screen.

#### Scenario: Camera switched on with the phone locked
- **WHEN** the owner locks the phone and then switches the camera on
- **THEN** Remote connects without unlocking the phone and sends the location

#### Scenario: Camera switched off and on again
- **WHEN** a camera connected in the background is switched off
- **THEN** the search starts again with frequent checks

#### Scenario: GPS turned off while waiting
- **WHEN** the owner turns GPS off while the app waits for the camera, and then locks the phone
- **THEN** the connection started in the background requests no location

### Requirement: Search without opening the app
The search SHALL start after an app update and after a phone restart, and SHALL wait for Bluetooth when it is off. Android gives no location to such a start, so the notification MUST say that the app has to be opened to send GPS. Opening the app SHALL add the location to a connection already made.

#### Scenario: Camera switched on after an update
- **WHEN** the app was updated and not opened, and the owner switches the camera on
- **THEN** Remote connects without the location, and the notification asks to open the app

### Requirement: Owner's decisions stay in force
The search MUST NOT look for a camera that the owner disconnected or sent to sleep, and MUST NOT take a camera that Files, an export or a stream uses. Closing the app from its menu SHALL end the search.

#### Scenario: Disconnected by the owner
- **WHEN** the owner disconnects the camera and leaves the app
- **THEN** no search starts

#### Scenario: Stopped from the notification
- **WHEN** the owner taps Stop searching
- **THEN** the search and its notification end until the owner opens the app again, updates it or restarts the phone

### Requirement: Checks of a camera in range
A switched-off camera advertises like a working one, so the app SHALL confirm that it answers before connecting Remote. It SHALL check a camera in range with pauses of about 2 seconds, and of about 15 seconds after 3 hours of searching without a connection.

#### Scenario: Camera stays off nearby
- **WHEN** a switched-off camera is in range for hours
- **THEN** the app checks it less often and shows no connection
