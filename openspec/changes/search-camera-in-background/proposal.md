## Why

The camera is found only while the app is on screen. With the phone locked, switching the camera on starts nothing, so recordings have no location.

## What Changes

- Look for Auto-connect cameras while the app is not on screen, for 12 hours after the last connection or after leaving the app.
- Show a notification with an action that ends the search.

## Capabilities

### New Capabilities
- `background-camera-search`: finding a switched-on camera without a screen.

### Modified Capabilities
None.

## Impact

The Remote foreground service. No new permissions. Uses charge of the phone and of a switched-off camera in range.
