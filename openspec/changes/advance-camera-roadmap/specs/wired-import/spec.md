# Spec Delta

## Purpose

Allow a phone acting as a USB host to browse and copy camera originals without wireless setup.

## ADDED Requirements

### Requirement: Explicit USB access
Export from camera SHALL offer wired access only for an attached, supported device authorized by the owner. Access is read-only unless the scenario deletes verified originals. It MUST distinguish missing host capability, permission denial, charge-only or unsupported mode and an empty supported storage.

#### Scenario: Camera exposes supported storage
- **WHEN** the owner grants access to the connected camera and chooses wired import
- **THEN** the plan lists its new originals without requiring BLE or joining the camera access point

#### Scenario: No usable storage
- **WHEN** access is denied or the device exposes no supported storage interface
- **THEN** the app explains the limitation, releases unused resources and keeps wireless import available

### Requirement: Safe wired delivery
Wired import SHALL copy selected originals without modifying camera storage, except for the deletion that a scenario requests, and MUST publish only complete files to the requested destination or Prepare.

#### Scenario: Unplug during a batch
- **WHEN** the camera is detached during the second file
- **THEN** the first completed result survives, the partial is not published and no further reads use the disconnected device

#### Scenario: Completed original
- **WHEN** the transfer succeeds
- **THEN** the saved file is byte-identical to its source and appears once in the selected workflow
