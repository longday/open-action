## Why

The camera is found only while the app is on screen. With the phone locked, switching the camera on starts nothing, so recordings have no location.

## What Changes

- Look for Auto-connect cameras all the time while the app is not on screen, less often after 3 hours without a connection.
- Start the search after an app update and a phone restart, and again when Android ends the process.
- Show a notification with an action that ends the search.

## Capabilities

### New Capabilities
- `background-camera-search`: finding a switched-on camera without a screen.

### Modified Capabilities
None.

## Impact

The Remote foreground service. One new permission, granted without a question: to start after a phone restart. Uses charge of the phone and of a switched-off camera in range.
