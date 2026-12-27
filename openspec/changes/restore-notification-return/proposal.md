# Proposal

## Why

The connection notification offers Disconnect All but tapping its body does not reopen Open Action (#4). Returning must preserve the current task and show actual camera state, not assume that a missing UI binding means a lost link (#5).

## What Changes

- Return to the existing app task from the notification without sending a camera command or replacing the current screen.
- Verify launcher and notification return against service state, distinguishing actual link loss from missing or stale readings.

## Capabilities

### New Capabilities

- `camera-session-return`: safe re-entry and accurate state after backgrounding.

### Modified Capabilities

None.

## Impact

Android connection notification and lifecycle checks for the remote and video editor. No changes to BLE commands, reconnect policy, permissions or exports.
