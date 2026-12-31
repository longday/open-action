# recording-haptics Specification

## Purpose

Let users feel that the camera is recording without watching the remote or keeping the phone display on.

## Requirements

### Requirement: Confirmed recording reminders
The phone SHALL request one vibration at the first fresh confirmation of recording and repeat at the configured start-to-start interval only while a connected camera still confirms recording. Reminders SHALL be independent of the screen, remote view and GPS transmission, subject to Android vibration policy.

#### Scenario: Camera starts recording
- **WHEN** recording starts on the camera or through the remote and the first live recording report arrives
- **THEN** the phone requests one pulse and repeated status reports do not restart or multiply the schedule

#### Scenario: Screen off
- **WHEN** the user locks the phone or leaves the app during confirmed recording with GPS uploads off
- **THEN** reminders continue and reopening the app does not add an extra pulse

#### Scenario: Silent mode
- **WHEN** the phone is in silent mode or notification vibration is off during confirmed recording
- **THEN** the app still requests reminders that these settings do not mute

#### Scenario: No live recording
- **WHEN** the last confirming camera stops recording, reports pre-recording or unknown status, loses its link, stops sending fresh reports, or the service ends
- **THEN** no more pulses are requested until new live recording confirmation arrives

#### Scenario: Late report
- **WHEN** the camera sends other data but its recording state is missing for 2 seconds
- **THEN** the phone asks for the state again, and a pulse that has begun is not cut short

#### Scenario: Unconfirmed command
- **WHEN** the user requests recording or reconnects with only a historical reading
- **THEN** no reminder starts from that event alone

### Requirement: User-adjustable pulse and interval
The app SHALL default to a 100 ms pulse every 3 seconds and persist independent duration and interval settings and an off option. Pulses MUST NOT overlap.

#### Scenario: Change settings
- **WHEN** the user changes one timing value and reopens the app
- **THEN** the new value persists without changing the other timing value

#### Scenario: Invalid timing
- **WHEN** either value is nonpositive or the pulse is at least as long as the interval
- **THEN** the app explains the invalid input and retains the last valid settings

#### Scenario: Disable reminders
- **WHEN** reminders are turned off while recording
- **THEN** further pulses stop without stopping recording or the camera connection
