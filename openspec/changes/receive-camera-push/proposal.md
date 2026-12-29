# Proposal

Superseded by `add-export-wizard`: the owner starts every transfer on the phone, and SMB receiving is removed.

## Why

The initiator selects the transport (#15). Downloads started on the phone already read originals over the camera connection. When the camera starts the transfer, the phone needs a receiver that keeps running and handles files nobody selected in advance.

## What Changes

- Add a receive mode the owner turns on once. The camera sends recordings to the phone over a shared local Wi-Fi network or the phone's own hotspot until phone storage reaches a configured percentage.
- Keep received originals in a visible inbox folder on the phone until the owner handles them.
- Add optional automatic processing: write the recording's GPS location, cut videos into parts no larger than a configured size and save the results to a folder the owner chooses, from which another app can upload them. Delete the inbox original after every result is verified.
- Add an optional setting, off by default, that deletes a file from the camera once it is safely on the phone.
- Replace the selected-file SMB delivery planned in `configure-action6-nas`. Its receiver, network selection and camera commands are reused.

## Capabilities

### New Capabilities
- `camera-push-inbox`: Receive recordings the camera sends on its own, limit storage use, process them and optionally delete the camera copy.

### Modified Capabilities

## Impact

`nas/` receiver, camera setup and foreground service; the split and GPS code in `net/`; camera listing and deletion over the shared network; settings, notification and strings in six locales. Out of scope: uploading to any cloud, home NAS destinations, cameras other than Action 6 and changes to **Download**.
