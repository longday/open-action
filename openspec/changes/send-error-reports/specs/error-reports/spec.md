## ADDED Requirements

### Requirement: Reports only with consent
App settings SHALL have an option to send error reports, off by default, that says what is sent and to whom. While it is off, the app MUST NOT contact the report service. Turning it off SHALL delete the reports that were not sent yet.

#### Scenario: Option was never turned on
- **WHEN** the app crashes
- **THEN** nothing is sent, now or later

#### Scenario: Option turned on
- **WHEN** the app crashes
- **THEN** the report is sent at once or when the app starts again

### Requirement: Fixed content
A report SHALL hold only events, reasons, numbers and yes/no values from a list in the app, the place of a crash in the code, the app and Android versions and the phone model. It MUST NOT hold file or camera names, addresses, locations, passwords, the text of exceptions or a number that identifies the installation.

#### Scenario: Exception names a file
- **WHEN** an exception whose text contains a file name crashes the app
- **THEN** the report shows its type and place without the text

### Requirement: Camera failures
The app SHALL report as a problem a connected camera that stops answering or whose link is lost for good, and an app process that Android ended while it was in use.

#### Scenario: Camera goes silent
- **WHEN** a connected camera stops answering without being switched off
- **THEN** a problem is reported with the time since the connection and whether it was recording

### Requirement: Few reports
One phone SHALL report the same problem of the same app version at most once in 24 hours, and at most 10 problems in 24 hours. The log of events SHALL have at most 500 lines in 24 hours. Restarts of the app MUST NOT reset these limits.

#### Scenario: Crash at every start
- **WHEN** the app crashes at the same place each time it starts
- **THEN** one report is sent in 24 hours

### Requirement: Reports without internet
A report made without internet SHALL be kept and sent later.

#### Scenario: Phone is offline
- **WHEN** a problem happens without internet and internet returns
- **THEN** the report arrives
