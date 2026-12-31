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
- **THEN** it names exactly the recognised models that GPS sync is offered for

#### Scenario: Dialog not opened while GPS sync runs
- **WHEN** GPS sync is active
- **THEN** the rate dialog stays unavailable as today and no hint replaces that behavior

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
- **WHEN** a camera card is shown
- **THEN** the offered actions are identical to the behavior before this change

#### Scenario: Translations complete
- **WHEN** the project's lint runs over the resources
- **THEN** it reports no missing translation for any hint string
