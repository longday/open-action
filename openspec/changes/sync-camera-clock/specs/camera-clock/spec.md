## ADDED Requirements

### Requirement: Refresh camera time
An active Files session SHALL request the phone time and timezone on connect and every minute while browsing, without consuming other commands’ replies.

#### Scenario: Long session
- **WHEN** one minute has elapsed since a time request and playback remains active
- **THEN** send fresh phone time and timezone on the existing connection

#### Scenario: Closed session
- **WHEN** the camera session ends
- **THEN** stop sending time requests

#### Scenario: Action 6 before Remote
- **WHEN** starting a fresh Remote link to an Action 6 with a saved Files credential and no confirmed Remote clock update in the last minute
- **THEN** request time and timezone once over Bluetooth only after the camera confirms existing DUML pairing
- **AND** continue to Remote on success, refusal, missing reply or write failure without waiting more than 1.2 seconds for the clock exchange
- **AND** never reopen the link for clock refresh or delay a recovery attempt

#### Scenario: Remote support
- **WHEN** the camera does not acknowledge SetTime over Remote
- **THEN** do not send repeated unsupported requests or report GPS writes as clock synchronization

### Requirement: Show whether the camera took the time
The camera card SHALL show when the camera last confirmed the phone time. A request alone MUST NOT count as a confirmation.

#### Scenario: Confirmed
- **WHEN** the camera answers a time request with success
- **THEN** the card shows that the clock is set and the time of the answer

#### Scenario: Missing or refused
- **WHEN** a request on connect gets no answer or a refusal and the last confirmation is more than a day older
- **THEN** the card warns that the time is not confirmed and asks to check the date on the camera

#### Scenario: Single lost answer
- **WHEN** a request gets no answer within a day of a confirmation
- **THEN** the card keeps showing the last confirmation
