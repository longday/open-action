# failure-reporting Specification

## Purpose

Defines how failures in the Bluetooth, Wi-Fi join and GPS-sync code are recorded in the log with their cause, which of them the user is told about, and which stay quiet, so a tester's log explains what a user saw as "it did nothing".

## Requirements

### Requirement: Failures are logged with their cause
Whenever an exception or failure result is caught on a Bluetooth, Wi-Fi join or GPS-sync path, the app SHALL write one log line containing the failing operation, the exception class and a sanitized single-line message, to logcat and, when "Save logs" is on, to the log file.

#### Scenario: Exception is caught while sending a remote command
- **WHEN** a remote command (record, mode, sleep, quick switch, highlight) throws while being written to the camera
- **THEN** the log contains a line naming the operation and the exception class, and the command is still reported to the user as not sent

#### Scenario: Message contains control characters or is very long
- **WHEN** a failure is formatted for the log and its message spans several lines or exceeds the length limit
- **THEN** the logged line is a single line truncated to the limit

#### Scenario: Failure has no message
- **WHEN** a failure with a null or blank message is formatted
- **THEN** the line contains the exception class name and no placeholder text such as `null`

### Requirement: Failure logs never contain credentials or coordinates
Failure log lines SHALL include only the operation label, exception class and exception message, and callers SHALL NOT pass Wi-Fi passphrases, GPS coordinates or other user data as part of the operation label.

#### Scenario: Wi-Fi bind diagnosis fails
- **WHEN** binding a socket to the camera network throws
- **THEN** the log line carries the errno text and exception class and does not carry the SSID passphrase

#### Scenario: GPS provider rejects updates
- **WHEN** requesting location updates from a provider throws
- **THEN** the log line names the provider and the failure cause and contains no latitude or longitude

### Requirement: GPS-sync failures the user cannot otherwise see are shown
When GPS sync ends or cannot start for a reason the user did not request, the app SHALL show a localized message naming the cause category, instead of silently dropping the camera or stopping the service.

#### Scenario: Foreground service start is refused
- **WHEN** the system refuses to start the GPS-sync foreground service because the permission is missing or the start is not allowed
- **THEN** the service stops, the cause is logged, and the main screen shows a message distinguishing "permission" from "not allowed right now"

#### Scenario: Camera cannot be reached on the first connect
- **WHEN** the first connection attempt to a camera times out, fails or cannot be started, and no retries are allowed
- **THEN** the camera is removed, the cause is logged, and the main screen shows a message naming that camera

#### Scenario: Camera is lost after retries are exhausted
- **WHEN** an established link drops and the reconnect budget is used up
- **THEN** the camera is removed, the cause is logged, and the main screen shows a message naming that camera

#### Scenario: User stops sync or the camera goes to sleep on request
- **WHEN** the user disconnects a camera, stops GPS sync, or the link ends because a sleep request was queued
- **THEN** no failure message is shown

#### Scenario: No UI is attached
- **WHEN** a GPS-sync failure happens while no main screen is listening
- **THEN** the failure is logged and no message is queued for later display

### Requirement: Missing location providers are reported
When GPS sync is running with location enabled and every location provider rejects the subscription, the app SHALL log each rejection with its cause and show a localized message that GPS data is unavailable.

#### Scenario: All providers reject updates
- **WHEN** location updates cannot be subscribed from any provider
- **THEN** each rejection is logged with the provider name and cause, and the main screen shows one message that location is unavailable

#### Scenario: At least one provider works
- **WHEN** some providers reject updates and one is accepted
- **THEN** rejections are logged and no message is shown

#### Scenario: GPS is switched off by the user
- **WHEN** GPS sync runs with the GPS rate set to off
- **THEN** no provider is subscribed and no location message is shown

### Requirement: Battery telemetry failures are logged
When GPS sync or the battery history dialog cannot write or read persisted battery samples, the app SHALL log the cause in the log file, SHALL NOT interrupt the user when a background write fails, and SHALL keep showing the existing "unavailable" message when a read fails.

#### Scenario: Background write fails
- **WHEN** storing a battery sample throws while GPS sync is running
- **THEN** no message is shown, the cause is logged, and repeats are logged at most once per 15 seconds

#### Scenario: History cannot be loaded
- **WHEN** the battery history dialog requests samples and reading them throws
- **THEN** the cause is logged and the dialog shows its existing "unavailable" message

#### Scenario: History loads normally
- **WHEN** the read succeeds
- **THEN** no failure line is written and the dialog behaves as before

### Requirement: Wake advertising failures are logged with the platform cause
When a camera wake advertisement cannot start or fails, the app SHALL log the platform error code or exception class in addition to showing the existing outcome message.

#### Scenario: Platform reports an advertising failure code
- **WHEN** the advertiser callback reports a start failure with an error code
- **THEN** the log contains the error code and the user sees the existing "could not send the wake request" message

#### Scenario: Advertising throws
- **WHEN** starting the advertisement throws a security, state or argument exception
- **THEN** the log contains the exception class and the user sees the existing message for the matching outcome

### Requirement: Best-effort cleanup is silent to the user but logged
Cleanup that releases a radio, network or location resource SHALL NOT interrupt the user when it fails, and SHALL log the cause once per failure.

#### Scenario: Releasing a location subscription fails
- **WHEN** removing location updates or the satellite callback throws while GPS sync stops
- **THEN** no message is shown, the cause is logged, and the remaining cleanup steps still run

#### Scenario: Closing a GATT connection throws
- **WHEN** closing a Bluetooth connection throws
- **THEN** no message is shown, the cause is logged, and the client reference is cleared

#### Scenario: Unregistering the Wi-Fi network callback fails
- **WHEN** unregistering the camera network callback or clearing the process network binding throws
- **THEN** no message is shown and the cause is logged

### Requirement: Expected noise stays silent
Failures that occur routinely during normal operation and carry no user consequence SHALL NOT be logged per occurrence or shown.

#### Scenario: Notification is not a DUML frame
- **WHEN** a Bluetooth notification does not parse as a DUML frame
- **THEN** the raw frame is still delivered and no failure line is written for it

#### Scenario: Device name is hidden by missing permission during a scan
- **WHEN** reading a scanned device's name throws a security exception
- **THEN** the device is treated as unnamed and no failure line is written

### Requirement: Repeating failures are logged at a bounded rate
A failure on a periodic path (GPS push at up to 1 Hz) SHALL be logged on first occurrence and then no more than once per 15 seconds, and SHALL be logged again after the path has succeeded in between.

#### Scenario: GATT write throws on every GPS push
- **WHEN** every GPS push throws for a minute
- **THEN** the log contains the first occurrence and at most one more line per 15 seconds

#### Scenario: Write recovers and fails again
- **WHEN** a failing write succeeds once and then fails again
- **THEN** the second failure is logged immediately

### Requirement: Unknown diagnostics are reported as unknown
Network diagnostics SHALL report a value as unknown when the probe for it fails, and SHALL NOT report it as negative.

#### Scenario: VPN probe throws
- **WHEN** checking whether a VPN applies to the app throws while diagnosing a failed network bind
- **THEN** the diagnosis text states the VPN state as unknown and the probe failure is logged

#### Scenario: VPN probe succeeds
- **WHEN** the VPN probe returns a result
- **THEN** the diagnosis text states yes or no as before

### Requirement: New user-facing failure messages are localized
Every failure message introduced for these paths SHALL exist in the default English resources and in the German, Spanish, Russian, Ukrainian and Simplified Chinese resources, without suppressing missing-translation lint.

#### Scenario: Lint runs on the resources
- **WHEN** Android lint checks the resources
- **THEN** it reports no missing translation for the new messages

### Requirement: Log folder of the owner's choice
While Save logs is on, the app SHALL write the log to the folder the owner chose, one file per day, also from background work and after a restart of the app, without asking again. It MUST NOT delete anything there. Choosing another folder MUST NOT take away the app's access to the previous one, where an export may save. Without a chosen folder, or when it does not open, the log SHALL go to the app's own folder, and App settings MUST say that the chosen one does not open.

#### Scenario: App starts again
- **WHEN** the app or its background work starts on the same day with Save logs on
- **THEN** new lines are appended to that day's file in the chosen folder

#### Scenario: Folder is gone
- **WHEN** the chosen folder was deleted
- **THEN** the log goes to the app's own folder, and App settings asks to choose a folder again

### Requirement: The log shows that it is being written
Every line SHALL reach the file at once. While Save logs is on and the phone is awake, the app SHALL add a line every minute that says what it is doing, and then open the day's file in the chosen folder anew, so that file managers show its new size.

#### Scenario: Nothing happens
- **WHEN** the app waits for a camera and the owner watches the file
- **THEN** a new line comes every minute

#### Scenario: File deleted while the app runs
- **WHEN** the owner deletes the day's file
- **THEN** the app creates it again within about a minute

### Requirement: Reasons of earlier process ends
When a log starts, the app SHALL write when and why Android ended its earlier processes, as far as Android reports it. Each end SHALL be written once.

#### Scenario: The phone ends the app in the background
- **WHEN** the phone ends the app and the app starts again with logs on
- **THEN** the log names the time and the reason of that end
