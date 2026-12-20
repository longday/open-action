# Spec Delta

## Purpose

Keep the gallery truthful and preserve download progress across repeated camera network interruptions.

## ADDED Requirements

### Requirement: Camera network status
The gallery SHALL distinguish connected, reconnecting and disconnected states using the active camera connection, not the cached gallery or the presence of another Wi-Fi network.

#### Scenario: Lost camera network
- **WHEN** the active camera network is lost while the gallery is visible
- **THEN** the connected label disappears immediately, the selection remains and rotation shows the same current state
- **AND** only a usable reconnection to the current camera restores the connected label

### Requirement: Repeated transfer recovery
The app SHALL automatically resume interrupted resumable jobs once per successful recovery within the bounded rejoin budget. Completed jobs MUST NOT restart and partial output MUST NOT be published.

#### Scenario: Two losses during one video
- **WHEN** the network drops near 1 MB and again near 44 MB and recovers both times, before or after each previous worker exits
- **THEN** one worker resumes from each verified partial length, preserves the queue and produces one complete playable copy without another tap

#### Scenario: Delayed or absent loss callback
- **WHEN** a transport failure pauses a job before the matching network loss is reported
- **THEN** the pending job remains recoverable, and repeated events cannot start concurrent jobs or retry indefinitely

#### Scenario: Recovery stops
- **WHEN** automatic recovery fails or reaches its limit
- **THEN** the gallery offers a localized retry with the queue and resumable data intact
- **AND** cancellation, stale callbacks, permission failures and storage errors never trigger automatic network retries
