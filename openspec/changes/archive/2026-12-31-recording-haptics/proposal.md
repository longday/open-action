# Proposal

## Why

A user carrying the phone cannot tell by touch whether the camera is still recording (#14). A shutter press alone cannot confirm recording.

## What Changes

- Provide a 100 ms vibration every 3 seconds by default while recording is confirmed, including with the screen off.
- Let the user change duration and interval independently or turn reminders off.
- Stop reminders on loss of confirmation. Keep signal-loss diagnosis separate (#5).

## Capabilities

### New Capabilities

- `recording-haptics`: phone reminders driven by live camera recording status.

### Modified Capabilities

None.

## Impact

Android remote service, vibration permission, localized app settings and timing tests. No camera protocol, GPS frequency or reconnection changes.
