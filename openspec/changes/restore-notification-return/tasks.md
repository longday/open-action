# Tasks

## 1. Notification return (#4)

- [x] 1.1 Add the immutable launcher activity action to GpsService; verify the independent Disconnect All action, debug assembly and lint.
- [x] 1.2 Tap the Android notification from Home, another app and the lock screen. Check task identity, no duplicate activity, preserved editor state and no session or command restart.

## 2. State restoration (#5)

- [x] 2.1 Exercise launcher and notification return with simulated state after Home, switching apps and locking. Check current phase and fresh versus historical readings independently of UI binding lifetime. Record what the fixture cannot prove in #5.
- [x] 2.2 After a camera shortcut launch, return via the app icon with an unsaved edit. Verify that no duplicate home screen remains, the editor retains its input and normal startup and notification return still work.

## 3. Manual hardware acceptance

- [x] 3.1 On physical Android with Action 6, repeat notification returns during capture; confirm uninterrupted recording, unchanged peer, fresh telemetry and separate intentional Disconnect All in #4.
- [ ] 3.2 On HyperOS with default battery settings, test Home, app switch and lock for 30 s, 2 min and 10 min each, idle and recording. Compare service, GATT, keepalive, observation timestamps and UI. Verify bounded recovery on real link loss. Record sanitized results and any isolated failure in #5.
