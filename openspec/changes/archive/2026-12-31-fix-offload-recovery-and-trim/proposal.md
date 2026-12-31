# Proposal

## Why

An Action 6 transfer stopped after each phone Wi-Fi interruption and required reopening Offload. In portrait a start mark hid the end control, and downloading the same full clip twice produced numbered copies.

On the remote, the shutter sits at the bottom beside Disconnect, putting a disruptive action next to the main control.

## What Changes

- Recover the camera network and resume the outstanding transfer after repeated radio interruptions without reopening Offload.
- Keep both trim controls reachable when time labels expand.
- Center the shutter in the visible remote and prioritize shooting actions. Separate Disconnect from capture.
- Use battery and capture tiles for their associated actions and expose remote settings inline.
- Let users rename saved cameras locally without changing device identity or pairing.
- Recognize completed full videos even when Android changed the destination name. Do not remove user files or widen media permissions.

## Capabilities

### New Capabilities
- `camera-remote`: prioritize the connected camera controls without changing the discovery screen.
- `media-download`: recover an interrupted transfer, set a clip range and reuse an existing complete download.

### Modified Capabilities

None.

## Impact

Android remote layout, Offload connection and queue, preview layout, MediaStore lookup and JVM regression tests. No camera protocol changes or destructive migration.
