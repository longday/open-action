# Spec Delta

## Purpose

Keep camera downloads resumable and distinguish saved full videos from partial files and trims.

## ADDED Requirements

### Requirement: Recover when the Wi-Fi radio returns
The app SHALL retain selection and partial data during a radio outage and resume the transfer after the same camera becomes usable within a bounded recovery window. The app MUST NOT switch the phone radio on, treat a home network as camera connectivity, or require reopening Offload.

#### Scenario: Two radio interruptions
- **WHEN** phone Wi-Fi is switched off and back on twice during one full download and the camera remains available
- **THEN** each recovery resumes automatically from the verified prefix with one active writer, regardless of worker exit order
- **AND** only one complete video is published with the original bytes

#### Scenario: Failed or superseded recovery
- **WHEN** the radio stays off, the camera cannot be reached or the user cancels or changes camera
- **THEN** retries are bounded and stale events cannot reconnect or start work
- **AND** a failed current session offers a manual retry that can restore the camera link without discarding the queue

### Requirement: Both trim boundaries remain accessible
The preview SHALL keep both trim actions reachable with independent touch targets of at least 48 dp and show both marked times without obscuring playback controls.

#### Scenario: Set and change a range in portrait
- **WHEN** a user marks 0:08 and then 0:13 on a narrow portrait display with Russian labels or larger text
- **THEN** either boundary can still be changed, the requested interval can be queued and rotation preserves the selection

### Requirement: Reuse the published full video
The gallery, downloader and share action SHALL recognize the same accessible completed video even if the destination acquired an Android collision suffix. They MUST NOT treat a partial, a trim or an unrelated renamed clip as the full original.

#### Scenario: Android assigned a numbered name
- **WHEN** a full download is published as a numbered sibling of an inaccessible original and the same clip is requested again after restart
- **THEN** the accessible complete copy is reused and no second copy is created

#### Scenario: No usable saved video
- **WHEN** a previously saved copy was deleted or is no longer readable and no other verified copy is available
- **THEN** a new download remains possible without requesting broad library access or altering existing media
