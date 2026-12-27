# Proposal

## Why

In #5, fresh mode reports kept an old recording timer, battery and storage values on screen long after numeric updates stopped. The phone could stop reminding the user while the remote still claimed that recording was confirmed.

## What Changes

- Expire numeric recording confirmation independently of text mode updates, including when the remote is hidden.
- Keep available mode information and actual link phase. Mark historical measurements as historical and restore live values when confirmed.

## Capabilities

### New Capabilities

- `camera-telemetry-freshness`: distinguish a live connection from fresh measurements.

### Modified Capabilities

None.

## Impact

Camera link state, remote and saved camera displays, connection notification and tests. No protocol, retry, vibration cadence or automatic shutter changes.
