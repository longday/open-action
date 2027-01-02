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

#### Scenario: Camera sent to sleep from the app
- **WHEN** the owner sends the camera to sleep from Remote, locks the phone and later wakes the camera with its record button
- **THEN** the search is still running and Remote connects without opening the app

#### Scenario: Phone delivers no scan results with the screen off
- **WHEN** the phone holds back Bluetooth scan results while its screen is off, and a camera in range is switched on
- **THEN** a Bluetooth link that waits for the camera opens, the app checks the camera over it and connects Remote

#### Scenario: GPS turned off while waiting
- **WHEN** the owner turns GPS off while the app waits for the camera, and then locks the phone
- **THEN** the connection started in the background requests no location

### Requirement: Search without opening the app
The search SHALL start after an app update, and after a phone restart only when the owner turned that on in App settings, where it is off by default. It SHALL wait for Bluetooth when it is off. Android gives no location to such a start, so the notification MUST say that the app has to be opened to send GPS. Opening the app SHALL add the location to a connection already made.

#### Scenario: Camera switched on after an update
- **WHEN** the app was updated and not opened, and the owner switches the camera on
- **THEN** Remote connects without the location, and the notification asks to open the app

#### Scenario: Phone restarted
- **WHEN** the phone restarts and the owner did not turn the option on
- **THEN** no search starts until the app is opened

### Requirement: Permissions for a locked phone
App settings SHALL list nearby devices, precise location, notifications and unrestricted battery use, and on Xiaomi phones also Autostart and the battery saver, each with its state. A missing one MUST have a button that asks for it or opens the place to allow it. When the phone does not tell the state, the app MUST say so. While a camera has Auto-connect, My cameras SHALL name what is missing until it is allowed or the owner declines.

#### Scenario: Battery use is restricted
- **WHEN** a camera has Auto-connect and the phone restricts battery use of the app
- **THEN** My cameras asks to check the permissions, and the button there leads to the system question

#### Scenario: Permission refused for good
- **WHEN** Android no longer shows its question
- **THEN** the button opens the app's page in the phone's settings

### Requirement: Owner's decisions stay in force
The search MUST NOT look for a camera that the owner disconnected, and MUST NOT take a camera that Files, an export or a stream uses. Closing the app from its menu SHALL end the search.

#### Scenario: Disconnected by the owner
- **WHEN** the owner disconnects the camera and leaves the app
- **THEN** no search starts

#### Scenario: Stopped from the notification
- **WHEN** the owner taps Stop searching
- **THEN** the search and its notification end until the owner opens the app again, updates it or restarts the phone

### Requirement: Checks of a camera in range
A switched-off camera advertises like a working one, so the app SHALL confirm that it answers before connecting Remote. The time to answer SHALL count from the open Bluetooth link, because opening it can take many seconds with the screen off. It SHALL check a camera in range with pauses of about 2 seconds when a scan sees it and about 6 when the waiting link opens, and of 15 to 20 seconds after 3 hours of searching without a connection.

#### Scenario: Camera switched on with the app on screen
- **WHEN** the owner looks at the app and switches on a camera that was off
- **THEN** the app checks the camera as soon as it is seen, repeats the check over the same link instead of waiting to see the camera again, and connects Remote in seconds

#### Scenario: Connection right after a check
- **WHEN** Remote connects to a camera that has just answered a check
- **THEN** the app does not set the camera clock in this connection, because the camera does not accept it there

#### Scenario: Slow Bluetooth link
- **WHEN** the link to a switched-on camera opens only after 10 seconds
- **THEN** the app still waits for the answer and connects Remote

#### Scenario: Camera approves before the clock is set
- **WHEN** a camera that just woke up approves the connection while the app still sets its clock
- **THEN** the app keeps that connection, sends no second connection request and shows that the camera records

#### Scenario: Camera stays off nearby
- **WHEN** a switched-off camera is in range for hours
- **THEN** the app checks it less often and shows no connection
