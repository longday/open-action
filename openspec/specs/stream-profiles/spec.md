# stream-profiles Specification

## Purpose

Use saved RTMP and Wi-Fi combinations without retyping credentials and identify the exact stage of camera stream startup.

## Requirements

### Requirement: Manage reusable stream profiles
Stream SHALL let users create, edit, select and delete named profiles on the phone, even with the camera offline. Each profile contains one RTMP URL, Wi-Fi network name and optional password. Managing profiles MUST NOT start a stream.

#### Scenario: Upgrade and first use
- **WHEN** the user first opens Stream after upgrading with stored RTMP settings
- **THEN** the app preserves them in one selected, editable profile without duplicating it on subsequent launches
- **AND** a fresh install instead offers creation with no fictitious saved profile

#### Scenario: Create and edit
- **WHEN** the user saves a new or edited profile
- **THEN** it becomes selected and persists across restarts without changing any other profile
- **AND** blank names, duplicate names, blank URLs and blank network names produce field errors without overwriting saved data
- **AND** cancelling an edit leaves the original values and selection unchanged

#### Scenario: Delete a profile
- **WHEN** the user requests deletion
- **THEN** the app names the profile and requires confirmation before removing it
- **AND** deleting the selection requires an explicit new selection or creation before Start, even after relaunch
- **AND** deleting a different profile preserves the selection

### Requirement: Field visibility
The editor SHALL show the RTMP URL and Wi-Fi network name as plain text with no visibility icons. Only the password SHALL have an eye button and start masked. The profile picker SHALL use names, not credentials.

#### Scenario: Inspect a saved destination
- **WHEN** the user edits a profile, reveals its password and reopens the editor
- **THEN** the password is masked again and both other fields are still readable without toggles
- **AND** full URLs, stream keys and passwords do not appear in logs, progress, banners or deletion prompts

### Requirement: Explicit launch from a selection
Only an explicit Start SHALL use the selected profile for a new stream. Video options MUST remain independent of profile selection. Existing camera availability and competing-session restrictions SHALL apply.

#### Scenario: Switch destinations
- **WHEN** the user selects B after A and starts streaming
- **THEN** the camera receives B’s complete settings, including an empty password if applicable, with the chosen video options
- **AND** changing the saved selection later cannot redirect the active attempt

### Requirement: Follow startup progress
Stream SHALL show ordered steps, their status and elapsed time for the current attempt. Only applicable steps SHALL appear. An acknowledgement of Start MUST NOT be presented as proof that a receiver got video.

#### Scenario: Connect and return
- **WHEN** the user starts a stream, leaves the screen and returns during setup
- **THEN** the same checklist shows Bluetooth, pairing, preparation, camera Wi-Fi join, stabilization if supported, configuration and Start acknowledgement
- **AND** completed durations remain fixed, the current step advances with time and pending steps are distinct

#### Scenario: Failure, cancellation and retry
- **WHEN** a step fails or the user cancels setup
- **THEN** the checklist retains the interrupted step and its outcome, without marking later steps complete
- **AND** a new attempt starts with fresh timings and ignores late events from the previous one
