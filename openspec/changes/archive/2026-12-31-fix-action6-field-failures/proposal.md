# Proposal

## Why

On a Samsung phone, two readable Osmo Action 6 photos failed auto-import, six consecutive Offload connections failed during BLE setup, and a second Wi-Fi interruption required manual download recovery. The gallery still claimed connectivity after link loss, and the remote sometimes lost the reported 4K label or clipped translated controls.

## What Changes

- Accept complete JPEGs with trailing zero padding without rewriting files or relaxing transfer and duplicate checks.
- Recover from transient GATT setup failures and stalled MTU negotiation; explain terminal failures and offer a fresh attempt.
- Show actual camera connectivity and resume queued transfers across repeated interruptions without publishing incomplete copies.
- Keep confirmed capture details through partial updates and make long translated controls readable.

## Capabilities

### New Capabilities

- `action6-photo-import`: padded JPEG completeness and publication.
- `camera-connection`: bounded BLE setup recovery for remote and Offload.
- `media-download`: camera network state and repeated transfer recovery.
- `camera-remote`: trustworthy capture details and readable controls.

### Modified Capabilities

None in the main spec registry. These additions use the same paths as related unarchived changes without replacing their requirements.

## Impact

Android BLE setup, Offload connectivity, gallery and download state, photo validation, remote telemetry, Views, localized resources and regression tests. No new permissions, dependencies, changes to camera commands, destructive actions or changes to auto-import defaults.
