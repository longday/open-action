# action6-import-docs Specification

## Purpose

Defines what the Action 6 import guide in the repository root must tell readers, so that the document stays accurate about how the importer behaves, what it cannot do, how to build the app and how to test the importer on a real camera.

## Requirements

### Requirement: Guide describes this app
The guide SHALL describe the importer as a feature of Open Action built from this repository. It SHALL NOT instruct readers to clone, check out or patch the upstream Osmosis repository, and SHALL NOT state that a build or hardware test is missing when that is no longer the case.

#### Scenario: No upstream patch workflow
- **WHEN** a reader follows the guide from top to bottom
- **THEN** no step asks for `git clone` of upstream Osmosis, `git checkout` of an upstream commit or `git apply` of a patch file

#### Scenario: Upstream is credited, not instructed
- **WHEN** the guide mentions Osmosis
- **THEN** it does so only as origin and credit, with a link to the upstream-documentation file already linked from the README

### Requirement: Setup and trigger are documented
The guide SHALL state where the importer setting is, that it is off by default, and exactly when a run starts. It SHALL say that a run starts once per camera connection, when the camera's file list first arrives, and only for the Osmo Action 6 with no other download in progress and at least one JPG/JPEG in that first list.

#### Scenario: Reader can find and enable the setting
- **WHEN** a reader looks for the setting
- **THEN** the guide names its on-screen label as shown in the English app and says it is on the camera selection screen and disabled until switched on

#### Scenario: Reader knows when nothing happens
- **WHEN** the setting is on but the camera is not an Action 6, a download is already running, or the first list holds no JPG/JPEG
- **THEN** the guide's description tells the reader that no import starts

### Requirement: Limits are stated explicitly
The guide SHALL list the importer's limits: only the newest catalogue page the camera returns at connection time is considered, so older photos revealed by scrolling are never imported; only JPG/JPEG files are copied (no DNG, video or other formats); only the Osmo Action 6 is supported; a run starts only from a connection the user opens through Offload in the app; there is no automatic discovery or connection with the phone locked and no background retry.

#### Scenario: First-page limit is visible
- **WHEN** a reader wonders why an old photo was not imported
- **THEN** the guide's limits section says that only the first catalogue page is imported and that scrolling for more does not trigger an import

#### Scenario: Format limit is visible
- **WHEN** a card holds JPG, DNG and video files
- **THEN** the guide says only the JPG files are copied

### Requirement: Destination and safety are documented
The guide SHALL state that photos are written to the shared `Pictures/Action6` folder through Android's media APIs without a storage permission, that camera originals are never modified or deleted, and how an imported file is named relative to the camera file name.

#### Scenario: Reader can locate imported photos
- **WHEN** a run saves a photo
- **THEN** the guide tells the reader to look in `Pictures/Action6` and describes the file name as the camera name plus a short identity suffix

#### Scenario: Originals are safe
- **WHEN** the guide discusses the camera card
- **THEN** it states the importer only reads from the camera

### Requirement: Duplicates and retries are documented
The guide SHALL explain that photos already imported are skipped on later runs and counted as already saved, that failed photos are not marked as imported and are attempted again the next time Offload is opened with the importer on, but only while they are still on the first catalogue page, and that the importer remembers photos by camera, storage and path on the camera.

#### Scenario: Second run
- **WHEN** a reader repeats an import with the same card
- **THEN** the guide says previously imported photos are reported as already saved and only new photos are copied

#### Scenario: Retry only within the first page
- **WHEN** a failed photo has since been pushed past the first catalogue page by newer photos
- **THEN** the guide says it is no longer retried automatically

#### Scenario: Reused camera paths
- **WHEN** a card is formatted or its file numbering restarts so that new photos reuse earlier camera paths
- **THEN** the guide warns that such photos may be skipped as already imported, and marks this behavior as to be confirmed on a device

### Requirement: Failure reporting matches the app
The guide's failure-reporting section SHALL describe what the app shows today. After the per-reason import feedback exists, it SHALL describe the summary shown when a run has failures, the failure reasons, the short count message for runs without failures, and that an interrupted run is not reported as a failure. Before it exists, it SHALL describe only the single count message.

#### Scenario: Reasons are listed
- **WHEN** the feedback summary is shipped
- **THEN** the guide names each failure reason the summary can show and the action the user is advised to take for it

#### Scenario: No claim of unshipped behavior
- **WHEN** the feedback summary is not shipped
- **THEN** the guide does not mention reasons, dialogs or interrupted-run handling

### Requirement: Google Photos role is documented
The guide SHALL state that cloud upload is performed by Google Photos, not by the app, that the app never receives Google credentials, that backup must be enabled once for the `Action6` device folder, and that the camera's own Wi-Fi may have no internet.

#### Scenario: Upload responsibility
- **WHEN** a reader asks who uploads the photos
- **THEN** the guide answers that Google Photos does, using the reader's own backup quality and data settings

### Requirement: Build instructions match the repository
The guide SHALL give the repository's own build and verification instructions: the host build command, its prerequisites and outputs, and the CI debug artifact, consistent with the README. It SHALL state that the result is a debug-signed APK and that no release is published.

#### Scenario: Build command is the repo's
- **WHEN** a reader wants to build the app
- **THEN** the guide points to the same single build command as the README and names the debug APK location

### Requirement: Device test plan with expected results
The guide SHALL contain a numbered device test plan. Each step SHALL state the action and the expected observable result. The plan SHALL cover: first import, repeat import, a new photo, a non-JPG file left alone, a photo older than the first page left alone, both storage types, a connection drop during import, low phone storage, leaving the camera session mid-import, and Google Photos backup of the destination folder.

#### Scenario: Every step is checkable
- **WHEN** a tester follows a step
- **THEN** the step names a concrete expected result such as a count, a file location or a visible message

#### Scenario: Limits are exercised
- **WHEN** the tester reaches the limit steps
- **THEN** one step confirms that a DNG or video is not copied and another that a photo beyond the first page is not copied

#### Scenario: Hardware status is honest
- **WHEN** the plan has not been run on a camera
- **THEN** the guide says the importer has not yet been verified on hardware rather than implying it has

### Requirement: README and guide agree
The README's description of the importer SHALL agree with the guide on scope and limits, SHALL link to the guide, and SHALL NOT claim behavior the guide lists as a limit. The README link text SHALL describe the guide as the import guide and test plan.

#### Scenario: No contradiction
- **WHEN** the README says what the importer copies
- **THEN** it also states the first-page and JPG-only scope, using the same terms as the guide

#### Scenario: Link still works
- **WHEN** the README links to the import guide
- **THEN** the target file exists under the same file name
