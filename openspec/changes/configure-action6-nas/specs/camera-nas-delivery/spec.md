# Spec Delta

## Purpose

Let an Action 6 deliver selected originals directly to a phone on a shared local network, with Open Action handling setup and reception.

## ADDED Requirements

### Requirement: Local camera setup
Open Action SHALL configure a supported Action 6 from the phone alone, using the camera’s choice of available Wi-Fi networks and the phone as the authenticated NAS destination. It MUST leave automatic backup off and require neither internet access nor DJI Mimo.

#### Scenario: First setup without an existing profile
- **GIVEN** a paired camera with no NAS profile and a phone on an isolated LAN without internet
- **WHEN** the owner chooses a network visible to the camera and provides its credentials in Open Action
- **THEN** the camera joins that LAN and accepts the phone destination with automatic backup disabled
- **AND** setup alone transfers no recordings

#### Scenario: Setup finished
- **WHEN** the camera has accepted the destination and disabled automatic backup
- **THEN** the app states that nothing has been sent and waits for a separate confirmation before submitting the selection
- **AND** declining or not answering erases the destination and returns the camera to its own Wi-Fi without a transfer

#### Scenario: Camera cannot join the network
- **WHEN** scanning times out or the camera rejects the selected network
- **THEN** the app identifies the failed step and offers a fresh connection without claiming a bad password or starting a transfer

### Requirement: Isolated phone receiver
The phone SHALL accept only authenticated access to an isolated session folder over the selected local network. It MUST NOT expose other files, disclose credentials in diagnostics or keep a listener open beyond the session.

#### Scenario: Unavailable receiver
- **WHEN** the phone cannot start the receiver at its current LAN address
- **THEN** the app reports the receiver failure and does not submit a camera upload to an old address

#### Scenario: Access outside the session
- **WHEN** an unauthenticated client connects, a client requests another directory, or a previous session credential is reused
- **THEN** access is denied

### Requirement: Explicit delivery from Files
The app SHALL submit only the selected recordings for camera-initiated transfer. It MUST preserve the existing direct download choice, leave camera originals unchanged and report camera acceptance separately from receipt.

#### Scenario: Selected clip with a companion file
- **WHEN** the user chooses NAS delivery of one clip from the camera album
- **THEN** the app returns from camera Wi-Fi to the shared LAN and submits that selection to the camera
- **AND** the incoming original and matching preview represent one recording, not two imports

#### Scenario: Direct download
- **WHEN** the user selects the existing download action
- **THEN** the phone fetches the media without opening a NAS listener or modifying camera backup settings

### Requirement: Completion and interruption
Open Action SHALL expose only complete selected originals to Prepare. It MUST show the current step, distinguish received data from preallocated size and stop the receiver on success, cancellation or failure.

#### Scenario: Full-length temporary file
- **WHEN** a camera acknowledges a job and creates a full-size partial file
- **THEN** neither the acknowledgment nor the file length marks the recording complete
- **AND** only the finalized original matching the selected identity and expected size becomes available to Prepare

#### Scenario: Interrupted batch
- **WHEN** the network disappears or the user stops a transfer after one recording finished
- **THEN** the receiver closes, the completed recording remains available and unfinished data is not published
- **AND** the owner can retry unfinished recordings without duplicating the completed one
