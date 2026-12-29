# Spec Delta

## Purpose

Let an Action 6 send recordings to the phone on its own, within a storage limit, with optional processing and camera cleanup.

## ADDED Requirements

### Requirement: Transport follows the initiator
Transfers started on the phone SHALL read files from the camera over the existing camera connection without SMB or a network change. SMB SHALL be used only for transfers started by the camera while receive mode is on.

#### Scenario: Download in Files
- **WHEN** the owner taps **Download** in Files
- **THEN** the phone reads the files from the camera directly and no SMB listener opens

### Requirement: Unattended reception
While receive mode is on and the camera can reach the phone over the configured local network or the phone's hotspot, the app SHALL accept files from the paired camera without per-file confirmation. It MUST allow only authenticated access to its receiving folder, show an ongoing notification with a stop action and disclose what the camera will send before the mode is enabled.

#### Scenario: Camera sends a recording
- **WHEN** the camera sends a recording and its preview
- **THEN** the complete original appears once in the inbox and the preview is not kept

#### Scenario: Phone hotspot
- **WHEN** the owner chooses the phone hotspot instead of a shared network
- **THEN** the camera joins the hotspot and sends files to the phone without a router or internet access

#### Scenario: Network or address changed
- **WHEN** the phone switches between a shared network and its hotspot, or its address changes
- **THEN** the camera destination is updated without the owner entering an address before the app shows that it is ready to receive

#### Scenario: Mode turned off
- **WHEN** the owner turns receive mode off
- **THEN** the listener closes, camera automatic backup is disabled and the stored destination is erased
- **AND** if the camera cannot be reached, the app says that its settings could not be restored

### Requirement: Storage limit
The owner SHALL be able to set the percentage of phone storage at which reception stops. The app MUST count space needed for copies and processing and MUST NOT publish incomplete files.

#### Scenario: Limit reached
- **WHEN** accepting a file would exceed the limit
- **THEN** reception stops, received files remain and the app shows that the limit was reached
- **AND** the camera copy of the unreceived file is not deleted

#### Scenario: Space freed
- **WHEN** enough storage is freed while receive mode is on
- **THEN** reception resumes without a new setup and the file interrupted by the limit is received in full

### Requirement: Inbox without processing
With automatic processing off, received originals SHALL remain unchanged in a visible phone folder until the owner removes or processes them.

#### Scenario: Received only
- **WHEN** a recording arrives with automatic processing off
- **THEN** it stays in the inbox and nothing is written to the output folder

### Requirement: Automatic processing
With automatic processing on, the app SHALL write available GPS location, cut videos so that no part exceeds the configured size and save the results to the folder chosen by the owner. It SHALL delete the inbox original only after all results are complete and verified.

#### Scenario: Recording larger than the limit
- **WHEN** a received video exceeds the configured part size
- **THEN** the output folder contains consecutive parts no larger than that size and the inbox original is deleted

#### Scenario: No reliable GPS
- **WHEN** a recording has no reliable GPS data
- **THEN** it is still cut and saved, and the app reports that no location was added

#### Scenario: Processing fails
- **WHEN** processing is interrupted, the folder is unavailable or a part cannot be made within the limit
- **THEN** the inbox original remains, unfinished output is removed and the app offers a retry

### Requirement: Delete from the camera after receipt
The app SHALL offer a setting, off by default, that deletes a camera file after its original is complete on the phone. It MUST match the camera file by path, size and content samples immediately before deletion and MUST keep it when anything is uncertain.

#### Scenario: Setting off
- **WHEN** a file is received with the setting off
- **THEN** the camera file remains

#### Scenario: Verified receipt
- **WHEN** the setting is on and the saved original matches the current camera entry
- **THEN** the app deletes that camera file and no other

#### Scenario: Repeated file
- **WHEN** the camera sends a file that was already received earlier
- **THEN** the camera file remains, even if the setting is on

#### Scenario: Uncertain match
- **WHEN** the listing fails, the size or content differs, the content cannot be read or the file handle is shared
- **THEN** the camera file remains and the app reports that it was not deleted
