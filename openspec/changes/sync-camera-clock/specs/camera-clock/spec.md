## ADDED Requirements

### Requirement: Refresh camera time
An active Files session SHALL request the phone time and timezone on connect and every minute while browsing, without consuming other commands’ replies.

#### Scenario: Long session
- **WHEN** one minute has elapsed since a time request and playback remains active
- **THEN** send fresh phone time and timezone on the existing connection

#### Scenario: Closed session
- **WHEN** the camera session ends
- **THEN** stop sending time requests

#### Scenario: Remote support
- **WHEN** the camera does not acknowledge SetTime over Remote
- **THEN** do not send repeated unsupported requests or report GPS writes as clock synchronization
