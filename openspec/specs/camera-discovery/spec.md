# camera-discovery Specification

## Purpose

Defines how Open Action discovers nearby DJI and Xtra cameras over Bluetooth LE and how it tells the user what the scan is doing, what it found, and what to try when it finds nothing or cannot run.

## Requirements

### Requirement: Bounded scan window
A camera scan SHALL be a single passive BLE advertisement scan with no hardware filter that ends on its own after a fixed window of 4 seconds, or earlier when it fails, is replaced by a newer scan, or the activity is destroyed.

#### Scenario: Scan ends by itself
- **WHEN** a scan has been running for 4 seconds without a failure
- **THEN** the scan is stopped and the scan result is reported

#### Scenario: Newer scan replaces an older one
- **WHEN** the user starts a scan while an earlier scan's window has not yet elapsed
- **THEN** the earlier scan is stopped, its pending end-of-window work does nothing, and only the newer scan reports a result

#### Scenario: Window is not extended by activity
- **WHEN** camera hits keep arriving until the end of the window
- **THEN** the scan still stops at 4 seconds from its start

### Requirement: Scan progress indication
While a scan is running the dashboard SHALL show that a scan is in progress, using an indeterminate progress indicator and the number of cameras found so far, and the number SHALL update as new cameras are heard.

#### Scenario: Progress shown during scan
- **WHEN** a scan starts
- **THEN** the dashboard shows the progress indicator and the text "Scanning…" with a found count of 0, and the scan button is disabled

#### Scenario: Found count grows
- **WHEN** a camera that has not yet been seen in this scan is heard
- **THEN** the found count shown on the dashboard increases by one without waiting for the scan to end

#### Scenario: Progress cleared at end
- **WHEN** the scan ends for any reason
- **THEN** the progress indicator is no longer shown

### Requirement: Scan result summary
When a scan ends having heard at least one camera, the dashboard SHALL show how many saved cameras are in range, how many saved cameras exist and how many new cameras were found.

#### Scenario: Saved and new cameras found
- **GIVEN** two saved cameras
- **WHEN** a scan ends having heard one saved camera and one unsaved camera
- **THEN** the dashboard reports 1 of 2 saved cameras in range and 1 new camera

#### Scenario: Only a saved camera found
- **WHEN** a scan ends having heard only a saved camera
- **THEN** the result is a summary, not an empty-state message

### Requirement: Empty scan guidance
When a scan ends having heard no camera and nothing prevented the scan from running, the dashboard SHALL say that no camera was found and list what to check: that the camera is on and awake, and that a new camera has been activated once in DJI Mimo.

#### Scenario: Nothing heard
- **WHEN** a scan runs for its full window and no camera advertisement was recognized
- **THEN** the dashboard shows "no cameras found" with hints that the camera may be off or asleep and that a camera never activated in DJI Mimo cannot be paired

#### Scenario: Other Bluetooth devices were heard
- **WHEN** no camera was heard but other Bluetooth devices were counted
- **THEN** the guidance is still the empty-scan guidance, and no other device is named or listed

#### Scenario: Saved cameras exist but none heard
- **GIVEN** at least one saved camera
- **WHEN** a scan ends with no camera heard
- **THEN** the empty-scan guidance is shown and the saved cameras remain listed as saved

### Requirement: Missing permission is reported
If the runtime permissions needed to scan are not granted, the app SHALL NOT start a scan silently: it SHALL request them, and if the user denies them it SHALL show a visible "permission needed" status, with an action to allow again or, when the denial is permanent, to open the app's system settings.

#### Scenario: Denied once
- **WHEN** the user denies the permission request and the system would still show a rationale
- **THEN** the dashboard shows that the permission is needed and offers an action that requests it again

#### Scenario: Denied permanently
- **WHEN** the user denies the permission request and the system will not ask again
- **THEN** the dashboard shows that the permission is needed and offers an action that opens the app's system settings page

#### Scenario: Granted
- **WHEN** the user grants all requested permissions
- **THEN** the scan starts without a further tap

### Requirement: Bluetooth off is reported
If Bluetooth is off when a scan is requested, the app SHALL NOT start the scan; it SHALL offer to turn Bluetooth on and, if the user declines or Bluetooth is still off afterwards, SHALL show a visible "Bluetooth is off" status with a turn-on action.

#### Scenario: User declines the enable prompt
- **WHEN** a scan is requested with Bluetooth off and the user cancels the turn-on dialog
- **THEN** the dashboard shows that Bluetooth is off and offers a turn-on action

#### Scenario: Still off after the system prompt
- **WHEN** the user returns from the system enable request and Bluetooth is still off
- **THEN** the dashboard shows that Bluetooth is off and offers a turn-on action

#### Scenario: Turned on
- **WHEN** Bluetooth becomes enabled through the prompt
- **THEN** the scan the user asked for starts, with its original auto-select option preserved

### Requirement: Location services requirement is reported
On Android versions below 12, where Bluetooth scan results depend on the system Location setting, the app SHALL check that Location services are on before scanning and, when they are off, SHALL show a visible status with an action that opens the system location settings instead of running a scan that cannot return results.

#### Scenario: Android 10 or 11 with location off
- **GIVEN** a device running Android 10 or 11 with Location services off
- **WHEN** a scan is requested
- **THEN** no scan is started and the dashboard shows that Location services are off with an action that opens location settings

#### Scenario: Android 12 or newer
- **GIVEN** a device running Android 12 or newer
- **WHEN** a scan is requested with Location services off
- **THEN** the scan runs normally and no location warning is shown

### Requirement: Scan failures are reported
If the Bluetooth stack cannot start a scan or reports a scan failure, the scan SHALL end at once. When no camera had been heard, the dashboard SHALL show a failure status: Android's scan-start throttling explained as a rate limit with advice to wait, any other failure with the platform error code. When at least one camera had been heard, the scan SHALL be reported as a normal result.

#### Scenario: No LE scanner
- **WHEN** a scan is requested and the adapter provides no LE scanner
- **THEN** the scan ends immediately with a visible failure status instead of waiting for the window to elapse

#### Scenario: Throttled
- **WHEN** the platform reports that scanning started too frequently and no camera was heard
- **THEN** the dashboard says Android limits how often an app can scan, advises waiting about 30 seconds, and offers a scan-again action

#### Scenario: Other platform failure
- **WHEN** the platform reports any other scan-failed code and no camera was heard
- **THEN** the dashboard shows a failure status that includes the numeric code and offers a scan-again action

#### Scenario: Failure before any camera was heard
- **WHEN** a failure is reported and no camera was heard in the same scan
- **THEN** the scan ends at once and the dashboard shows the failure status, never the empty-scan guidance

#### Scenario: Failure after cameras were heard
- **WHEN** a failure is reported after at least one camera was heard in the same scan
- **THEN** the scan ends at once, the cameras found remain listed, and the outcome is reported as a result summary, not as a failure

### Requirement: One-tap rescan
The dashboard SHALL let the user start a new scan with a single tap from every end state of a scan (result, empty, permission, Bluetooth off, location off, failure), and SHALL NOT offer it while a scan is running or while a camera session holds the Bluetooth link.

#### Scenario: Rescan from empty state
- **WHEN** the empty-scan guidance is shown and the user taps the scan-again action
- **THEN** a new scan starts and the progress indication replaces the guidance

#### Scenario: Not offered while running
- **WHEN** a scan is running
- **THEN** the scan button and any scan-again action cannot be used

#### Scenario: Not offered during a session
- **WHEN** a GPS-sync or remote-control session holds the camera link
- **THEN** no scan status or scan-again action is shown

### Requirement: Scan status is accessible
Changes of the scan status text SHALL be announced to accessibility services and every status action SHALL be a focusable control with a text label.

#### Scenario: Result announced
- **WHEN** the scan status changes from progress to a result or an error
- **THEN** the new status text is announced politely by the screen reader

### Requirement: Other devices stay anonymous
Scan feedback and diagnostics SHALL NOT name, list or log any non-camera Bluetooth device; at most their count MAY be recorded in the diagnostic log.

#### Scenario: Only a count
- **WHEN** a scan ends having seen non-camera devices
- **THEN** the diagnostic log contains the number of such devices and no name or address of any of them, and the user-facing status contains neither

### Requirement: Scan feedback is localized
Every user-facing string introduced for scan progress, results, hints, errors and actions SHALL exist in the default English resources and in the German, Spanish, Russian, Ukrainian and Simplified Chinese resources.

#### Scenario: All locales present
- **WHEN** the lint MissingTranslation check runs
- **THEN** it reports no missing translation for any scan-feedback string
