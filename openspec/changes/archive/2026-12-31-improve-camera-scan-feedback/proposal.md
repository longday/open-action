# Proposal

## Why

Finding a camera is the first thing every user does, and today it fails silently. The visible screen is the remote dashboard; the selector group that holds the scan hint and the Rescan button is permanently `GONE`, so the only feedback is the "Find my cameras" button turning into a disabled "Scanning…" for four seconds. When the scan finds nothing there is no message at all, a refused Bluetooth permission or a failed scan is only written to the diagnostic log, and a user whose camera is asleep or not yet activated in DJI Mimo has no way to know why nothing appears.

## What Changes

- Show scan progress on the dashboard while a scan runs: an indeterminate progress bar and a live count of cameras found so far, replacing the bare button label change.
- Show a scan result on the dashboard when a scan ends: how many saved cameras are in range and how many are new, or, if no camera was found, an explicit empty state with troubleshooting hints (camera off or asleep, camera never activated in DJI Mimo, Bluetooth or location off, permission missing).
- Stop failing silently. Missing runtime permissions (including a permanent denial), Bluetooth switched off or left off after the enable prompt, Location services off on Android 10 and 11, no LE scanner, and `onScanFailed` (including Android's scan-start throttling) each become a distinct, visible status with a matching one-tap action (allow, open app settings, turn on Bluetooth, open location settings, scan again).
- Make rescanning one tap from every terminal state, and make a failed or empty scan end immediately instead of waiting out the fixed timer.
- Keep the 4 second scan window unchanged, give it a name, and log the time to first hit so later tuning is based on data (decision and justification in design.md).
- Classification of scan outcomes becomes a pure, JVM-tested function; new user-facing strings ship in all six locales.

Non-goals (new features, out of scope): continuous or background scanning, a cancel-scan control, pull-to-refresh, a camera-activation flow inside the app (activation stays in DJI Mimo), changing scan filters, changing what is logged about non-camera devices, any change to protocol bytes, command sequences or timing after connection, removing the hidden selector group, and the saved-camera out-of-range explanation (covered by `explain-out-of-range-saved-cameras`).

## Capabilities

### New Capabilities
- `camera-discovery`: How Open Action scans for nearby cameras over Bluetooth LE and reports progress, results, empty results and failures to the user, and how the user rescans.

### Modified Capabilities

None. `openspec/specs/` is empty, so discovery behavior is introduced as a new capability.

## Impact

- Code: `ble/OsmoScanner.kt` (failure callback, observable counters, window constant), `ui/MainActivity.kt` (`startCameraScan`, `promptEnableBluetooth`, `enableBtLauncher`, `onRequestPermissionsResult`, `rebuildCameraList`, `renderDashboard`, `onHit`), `ui/RemoteDashboardView.kt` (scan status card under the scan button), a new pure helper `core/ScanDiagnosis.kt` and its test `core/ScanDiagnosisTest.kt`, `res/values/strings.xml` and the same strings in `values-de`, `-es`, `-ru`, `-uk`, `-zh-rCN`.
- No camera protocol, GATT, DUML or timing change. Scanning stays a passive BLE advertisement scan with no hardware filter.
- Dependencies on other in-flight changes are recorded in design.md.
