# Proposal

## Why

The disconnected dashboard mixes phone tools, settings and empty telemetry with saved cameras. Its global Files button asks users to choose a camera twice, and the primary action on a card is implicit.

## What Changes

- Make My cameras the home screen. Put Add in the header, support pull-to-refresh and show a full-width card per camera.
+- Connect opted-in cameras when they appear on the open home screen. Disconnect and Stop end sessions without changing the opt-in.
- Give each saved camera explicit Remote and Files actions, independent battery and storage history targets, and a management menu. Show availability, launch selection and dated readings without treating them as live control state.
- Keep phone battery, tilt and GPS on the remote. Move global preferences and help to App settings, reached from the library.
- Preserve manual downloads, explicit pairing and network consent, existing shortcut targets, active sessions and capture safety. No new transfer modes or changes to camera commands.

## Capabilities

### New Capabilities

- `camera-library`: Browse cameras, inspect per-camera information and enter the chosen remote, manual gallery or app settings.

### Modified Capabilities

None.

## Impact

Android Views, MainActivity navigation, dashboard rendering, scan and connection routing, history selection, six locales, user instructions and focused tests. No stored identity migration, protocol changes or new service.
