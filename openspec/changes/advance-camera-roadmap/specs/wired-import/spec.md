# Spec Delta

## Purpose

Allow a phone acting as a USB host to browse and copy camera originals without wireless setup.

## ADDED Requirements

### Requirement: Explicit USB access
Export from camera SHALL offer wired access to camera storage that Android mounts as a drive, through a folder the owner allows. It MUST distinguish a camera that is not visible as a drive, a folder without recordings, withdrawn access and storage with nothing new.

#### Scenario: Camera exposes supported storage
- **WHEN** the owner allows the camera's folder and starts a scenario over USB
- **THEN** the plan lists its new originals without requiring BLE or joining the camera access point

#### Scenario: No usable storage
- **WHEN** access is refused or Android shows no camera drive
- **THEN** nothing is copied, a missing drive is explained and export over Wi-Fi stays available

### Requirement: Safe wired delivery
Wired import SHALL copy selected originals without modifying camera storage, unless the scenario deletes verified originals, and MUST publish only complete files.

#### Scenario: Unplug during a batch
- **WHEN** the camera is detached during the second file
- **THEN** the first completed result survives, the partial is not published and no further reads use the disconnected device

#### Scenario: Completed original
- **WHEN** the transfer succeeds
- **THEN** the saved file is byte-identical to its source and appears once in the selected workflow
