# saved-cameras Specification

## Purpose

Defines how a saved camera's Bluetooth availability is shown and explained to the user, what tapping an unavailable saved camera does, and which camera actions remain offered while the camera is out of range.

## Requirements

### Requirement: Saved camera availability states
Every UI surface that lists saved cameras SHALL derive one availability state per saved camera from the scan: IN_RANGE when the latest scan saw it, SEARCHING when a scan is running and has not seen it, NOT_FOUND when the latest completed scan did not see it, and UNKNOWN when no scan has run since the app started. A camera not yet seen MUST NOT be presented as out of range (no out-of-range icon, no dimming, no "not found" text) while SEARCHING or UNKNOWN.

#### Scenario: Seen camera is in range
- **WHEN** the latest scan has reported the saved camera's address
- **THEN** its availability is IN_RANGE, whether or not the scan is still running

#### Scenario: Scan running, camera not yet seen
- **WHEN** a scan is running and has not reported the saved camera
- **THEN** its availability is SEARCHING and not NOT_FOUND

#### Scenario: Scan finished without the camera
- **WHEN** a scan has completed since the app started and never reported the saved camera
- **THEN** its availability is NOT_FOUND

#### Scenario: No scan yet
- **WHEN** the app has just launched and no scan has run
- **THEN** the saved camera's availability is UNKNOWN and keeps the neutral saved-camera label

#### Scenario: Rescan restarts the search
- **WHEN** the user starts a rescan after a completed scan
- **THEN** every saved camera not yet reported by the new scan is SEARCHING until it is seen or the scan completes

### Requirement: Visible availability label
On every surface a saved camera SHALL show IN_RANGE, SEARCHING and NOT_FOUND as text ("in range", "searching", "not found nearby"), in addition to any icon or dimming. UNKNOWN is neutral: the card keeps the existing "Saved camera" label. A NOT_FOUND camera MUST remain legible and MUST NOT be conveyed by reduced opacity or an icon alone.

#### Scenario: Dashboard card shows the state
- **WHEN** a saved camera card is shown in the dashboard camera tray with availability NOT_FOUND
- **THEN** the card's secondary label reads "Saved · not found nearby" in the app language

#### Scenario: Unsaved cameras are unaffected
- **WHEN** a camera that is not saved is listed because a scan saw it
- **THEN** it keeps its existing NEW or "Nearby" presentation and shows no availability label

#### Scenario: Remote support is independent of Bluetooth range
- **WHEN** a scan checks saved cameras that do not support the remote
- **THEN** each disconnected card shows its own search or range result alongside the remote limitation
- **AND** TalkBack announces the range with the camera name

### Requirement: Availability exposed to assistive technology
Each saved camera entry whose availability is IN_RANGE, SEARCHING or NOT_FOUND SHALL expose it to TalkBack as a state description matching its visible label, so an unavailable camera is not announced as a plain enabled button. UNKNOWN exposes no state description.

#### Scenario: Screen reader on a not-found camera
- **WHEN** TalkBack focuses a saved camera with availability NOT_FOUND
- **THEN** it announces the camera together with the state "not found nearby"

### Requirement: Tap feedback for an unavailable saved camera
Opening the files of a saved camera whose availability is NOT_FOUND or UNKNOWN SHALL show a message naming the camera and saying it must be powered on and within Bluetooth range, then to rescan. Doing so for a SEARCHING camera SHALL say that the search is still running. Existing lockout messages (GPS link active, livestream active) take precedence, and tapping an IN_RANGE camera behaves exactly as before.

#### Scenario: Tap on a not-found camera
- **WHEN** the user taps a saved camera whose availability is NOT_FOUND and no lockout is active
- **THEN** a message names the camera and says to power it on, keep it within Bluetooth range and rescan, and no connection is started

#### Scenario: Tap while the scan is running
- **WHEN** the user taps a saved camera whose availability is SEARCHING
- **THEN** a message names the camera and says the scan is still looking for it, and no connection is started

#### Scenario: Lockout wins
- **WHEN** a GPS link or livestream holds the camera link and the user taps any saved camera
- **THEN** only the existing lockout message is shown

#### Scenario: In-range tap unchanged
- **WHEN** the user taps a saved camera whose availability is IN_RANGE and no lockout is active
- **THEN** the app connects to that camera as it did before this change

### Requirement: Link attempt to a not-found saved camera
A saved camera that supports the GPS-sync remote link SHALL stay selectable in the dashboard camera tray when its availability is NOT_FOUND. The app SHALL still start the link attempt, and the starting message SHALL say the camera was not found in the last scan and that the app is trying anyway with the camera powered on and nearby. When the camera is not NOT_FOUND the existing starting message is unchanged.

#### Scenario: Tray tap on a not-found camera
- **WHEN** the user taps a saved, GPS-sync-capable camera with availability NOT_FOUND in the dashboard tray and no lockout is active
- **THEN** the link attempt starts exactly as before and the toast says it was not found in the last scan and that the app is trying anyway

#### Scenario: Unsupported model keeps its message
- **WHEN** the user taps a saved camera whose model does not support the remote link
- **THEN** the existing "remote unavailable for this camera" message is shown regardless of availability

### Requirement: Actions available while out of range
The card menu of a saved camera SHALL offer reorder, wake and removal whatever its availability. Removing a camera with a remote connection or a livestream SHALL first end it; when that is not confirmed the camera SHALL stay saved and the app SHALL say so.

#### Scenario: Remove a connected camera
- **WHEN** the user confirms removal of a connected or connecting camera
- **THEN** the remote connection ends and the camera leaves the library

#### Scenario: Remove a streaming camera
- **WHEN** the user confirms removal of the camera that streams
- **THEN** the app stops the stream and removes the camera once the camera confirms
- **AND** an unconfirmed stop keeps the camera saved and shows the reason
- **AND** removing another camera leaves the stream running

#### Scenario: Delete works out of range
- **WHEN** the user deletes a NOT_FOUND saved camera through the card menu
- **THEN** the camera is forgotten after the existing confirmation, exactly as for an in-range camera

#### Scenario: Out-of-range action invoked without a device
- **WHEN** an action that needs the camera in range is invoked for a camera with no live scan result
- **THEN** the app shows the not-in-range explanation instead of failing silently

### Requirement: Localized availability messages
Every new or reworded user-facing availability string SHALL exist in the default locale and in German, Spanish, Russian, Ukrainian and Simplified Chinese, and MUST NOT rely on a MissingTranslation suppression.

#### Scenario: Lint passes without suppressions
- **WHEN** the project's lint runs
- **THEN** no MissingTranslation issue is reported for the availability strings and none of them carries a suppression

### Requirement: Camera protocol unchanged
Showing and explaining availability SHALL NOT alter the Bluetooth scan duration, scan filters, protocol bytes, command sequences or timing.

#### Scenario: Scan behavior identical
- **WHEN** a scan runs before and after this change
- **THEN** the scan filter, its duration and the commands sent to cameras are identical
