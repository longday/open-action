# Spec Delta

## Purpose

Tells users, at the point where they choose a limited action, what RTMP livestream, GPS sync and trimmed export can and cannot do, so a limit is not mistaken for a malfunction.

## ADDED Requirements

### Requirement: RTMP form states the link and browsing limits
The livestream form SHALL show a note, visible before the stream is started, that the stream runs over the Wi-Fi network entered in the form and that, while it is live, the camera's Bluetooth link is in use so media browsing and GPS sync are unavailable until the stream is stopped.

#### Scenario: Note shown before starting
- **WHEN** the user opens the livestream form for a camera
- **THEN** the note is visible together with the URL, network and quality fields, without scrolling past them or starting the stream

#### Scenario: Note does not change the form's behavior
- **WHEN** the user fills in the form and taps Start
- **THEN** validation, saved settings and the stream sequence behave exactly as before

### Requirement: GPS rate dialog explains the rate and model support
The GPS rate dialog SHALL show a note that the chosen rate is an upper target and not a guaranteed update rate, that a change takes effect the next time GPS sync starts, and the camera models GPS sync works on, with Xtra versions stated as not supported.

#### Scenario: Note shown with the options
- **WHEN** the user opens the GPS rate dialog while GPS sync is stopped
- **THEN** the options and the note are both visible, and choosing an option still saves it and closes the dialog

#### Scenario: Model list follows the model table
- **WHEN** the supported-model list is built
- **THEN** it names exactly the recognised models that GPS sync is offered for, and no model that the camera row hides the GPS tile for

#### Scenario: Dialog not opened while GPS sync runs
- **WHEN** GPS sync is active
- **THEN** the rate dialog stays unavailable as today and no hint replaces that behavior

### Requirement: Action tiles describe what they hold
Each of the Stream and GPS Sync tiles on a camera row SHALL carry a short description, shown on long-press and exposed to accessibility services, stating what the action does and that it holds the camera's Bluetooth link so media browsing is unavailable until it is stopped.

#### Scenario: Stream tile description
- **WHEN** the user long-presses the Stream tile or reads it with a screen reader
- **THEN** the description says it streams to an RTMP server and holds the Bluetooth link until stopped

#### Scenario: GPS tile description
- **WHEN** the user long-presses the GPS Sync tile or reads it with a screen reader
- **THEN** the description says it sends the phone's location to the camera and holds the Bluetooth link until stopped

#### Scenario: Tapping still acts
- **WHEN** the user taps either tile
- **THEN** the action starts exactly as before and no hint blocks it

### Requirement: Unsupported features are named on long-press
Long-pressing a camera row SHALL show one short message naming which of RTMP livestream and GPS sync are unavailable on that camera's model, and SHALL show nothing for a model that supports both.

#### Scenario: Model with neither feature
- **WHEN** the user long-presses a row for a camera that supports neither feature
- **THEN** a message names the model and says both RTMP livestream and GPS sync are unavailable

#### Scenario: Model with one feature
- **WHEN** the user long-presses a row for a camera that supports livestream but not GPS sync (or the reverse)
- **THEN** the message names only the unavailable feature

#### Scenario: Model with both features
- **WHEN** the user long-presses a row for a camera that supports both
- **THEN** no message appears and releasing the finger does not connect

#### Scenario: Swipe without actions
- **WHEN** the user swipes horizontally on a camera row with no available tiles
- **THEN** the row stays closed and no connection starts

#### Scenario: Xtra rebadge
- **WHEN** the row is an Xtra camera whose DJI twin supports GPS sync
- **THEN** the message names GPS sync as unavailable, matching the hidden GPS tile

#### Scenario: Message does not disturb swiping or tapping
- **WHEN** the user taps or swipes a row
- **THEN** selecting the camera and revealing the tiles behave as before

### Requirement: Trim controls state that trims are not frame-exact
While a trim mark is set on a video, the preview SHALL show a short note, wrapping if needed, that trims are not frame-exact: the clip starts on a keyframe and may begin before the start mark.

#### Scenario: Note appears with the first mark
- **WHEN** the user sets a start or end mark on a video
- **THEN** the note becomes visible with the trim controls

#### Scenario: Note hidden without marks
- **WHEN** a video is shown with no trim marks, or the marks are cleared by switching clip or chapter
- **THEN** the note is not shown

#### Scenario: Note not shown for photos
- **WHEN** a photo is previewed
- **THEN** no trim note is shown

#### Scenario: Export is unchanged
- **WHEN** a trimmed clip is downloaded
- **THEN** the exported clip is produced exactly as before, with the same keyframe-aligned stream copy

### Requirement: Hints are informational and localized
Every hint SHALL be informational only and SHALL NOT change which actions are offered, how they are gated, or any camera command. Every hint string SHALL exist in English, German, Spanish, Russian, Ukrainian and Simplified Chinese.

#### Scenario: Gating unchanged
- **WHEN** a model is shown with or without its Stream and GPS Sync tiles
- **THEN** the tile visibility is identical to the behavior before this change

#### Scenario: Translations complete
- **WHEN** the project's lint runs over the resources
- **THEN** it reports no missing translation for any hint string
