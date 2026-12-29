# Proposal

Superseded by `receive-camera-push`: downloads started on the phone read the camera directly, and SMB is used only when the camera starts the transfer.

## Why

Action 6 can send originals to a phone over a local network, but the verified workflow in #7 required DJI Mimo and a temporary receiver. Owners need to configure and run this transfer in Open Action alone (#15).

## What Changes

- Let the owner choose a camera Wi-Fi network and configure this phone as the NAS destination without internet, Mimo, a computer or developer tools.
- Offer camera delivery for selected recordings in Files alongside the existing direct download. Keep automatic backup off and camera originals intact.
- Show network, receiver, camera and transfer progress separately. Distinguish a submitted job from a completed recording and offer completed originals to Prepare.
- Limit authenticated SMB access to the transfer session and an isolated staging directory. Stop the listener on completion, cancellation or failure.

## Capabilities

### New Capabilities
- `camera-nas-delivery`: Configure local Action 6 delivery to the phone and receive selected originals safely.

### Modified Capabilities

## Impact

Camera session and BLE commands, Android networking and foreground service lifecycle, Files selection, local staging, Prepare, localized strings and a vetted SMB server dependency. No cloud backup, unattended library sync, router administration or changes to the existing camera HTTP download protocol.
