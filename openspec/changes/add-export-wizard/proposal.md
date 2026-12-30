# Proposal

## Why

Getting recordings off the camera, tagged, cut and into the right folder currently takes separate manual steps in Files and Video tools. The owner wants one saved scenario that is started when needed and tells beforehand what fits on the phone.

## What Changes

- Add export scenarios: files, processing, output folder, storage limit and removal from the camera.
- Support two connections: the camera's own Wi-Fi and a USB-C cable in the camera's USB mode.
- Before a run, compare new recordings with the space left under the limit and propose the set that fits.
- Choose Wi-Fi or USB when starting a scenario.
- Optionally estimate a missing GPS location between two known ones that are close enough.
- Process each moved original while the next one is copied.
- Remember verified exports, so a processed original is not exported again after it is removed from the phone.
- **BREAKING** (unreleased branch only): remove receiving over SMB, its phone hotspot and the camera's NAS profile. Neither is one of the chosen connections.

## Capabilities

### New Capabilities

- `export-scenarios`: saved scenarios, the plan before a run, transfer, processing, removal from the camera and recovery.

### Modified Capabilities

None. No main specs exist yet.

## Impact

- Reuses the camera Wi-Fi connection, resumable downloads, `Inbox`, `StorageLimit`, `SizedDelivery` and `CameraCleanup`.
- Replaces the receive screen and service and the USB status action. Removes the SMB dependency and permissions used only by it.
- Supersedes `receive-camera-push` and `configure-action6-nas`. For wired access it extends `wired-import` in `advance-camera-roadmap` with optional removal.
- Issues #15 and #22. Strings in six locales, README and protocol map.
