# Proposal

## Why

Leaving Files during a large import should not lose work. The remaining items in [#13](https://github.com/longday/open-action/issues/13) also need independent acceptance checks so unavailable hardware does not block gallery improvements.

## What Changes

- #18: Keep explicit imports alive outside Files, with progress, pause, resume, cancellation and safe recovery after process death.
- #19–20: Mark full originals saved in this session and show actual shooting details per file.
- #21–22: Support owner-approved Android companion association and direct wired import on verified USB interfaces.
- #23–25: Complete indexed Action transfers, verify additional aircraft and recover from Xtra disconnects without misdiagnosing credentials.

## Capabilities

### New Capabilities

- `background-import`: Android transfer lifetime, progress, interruption and recovery.
- `gallery-file-information`: session completion marks and per-file shooting details.
- `camera-association`: companion discovery, consent and removal alongside existing BLE pairing.
- `wired-import`: read-only camera browsing and copying via USB.
- `camera-transfer-compatibility`: indexed originals, aircraft sessions and model-specific disconnect recovery.

### Modified Capabilities

None. The main spec inventory is empty. Preserve the existing Files, Prepare, Remote and Close app contracts.

## Impact

Android services, notification actions, camera network ownership, local pending media, gallery and preview Views, BLE discovery, USB access and model-specific transports. Six app locales. No change to NAS provisioning, automatic backup, source media or remote control commands. Hardware results are tracked per device, separately from software tests.
