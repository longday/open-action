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
