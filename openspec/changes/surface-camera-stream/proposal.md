# Proposal

## Why

Starting a stream requires opening More connection options and swiping a row. Starting hides the controls on a different screen, and tapping the status banner stops the session without a labeled button.

## What Changes

- On supported camera cards stack Files above Stream at left. Keep Remote as the dominant right-hand action, spanning both rows and three quarters of the usable width.
- Replace the modal form with a dashboard-style stream screen for setup, progress, live status, cancellation, stopping and errors. Keep the advanced entry for discovered cameras.
- Show active status on the owning card. Returning home does not stop a session.

## Capabilities

### New Capabilities
- `camera-stream`: discover and control a camera livestream from its saved card or discovery row.

### Modified Capabilities

None.

## Impact

Camera library, navigation, RTMP form, session banner, translated resources and UI state tests. Keep current BLE ownership, camera command sequence and saved settings.
