# Tasks

Order: land after `split-main-activity` (see design.md, Dependencies). Verification commands are JVM-only: `bash tools/build-debug.sh` runs `:app:testDebugUnitTest`, `:app:lintDebug` and `:app:assembleDebug`.

## 1. Pure scan diagnosis

- [x] 1.1 Add `core/ScanDiagnosis.kt` with `ScanBlock`, `ScanAction` (`ScanBlock.action()`), `ScanStatus` and `ScanDiagnosis.preflight` / `finish` / `fromFailureCode` as specified in design.md Decision 2, with `6 -> THROTTLED` as a literal (API 29 has no public constant). Verify it compiles with no `android.*` imports.
- [x] 1.2 Add `core/ScanDiagnosisTest.kt` covering: preflight precedence (permission permanent > permission > Bluetooth off > location off > none); location only blocks when required and off; `finish` returns `Result` with correct in-range/saved/new counts when `hits > 0` even if a failure code is present; `finish` with no hits and code 6 -> `THROTTLED`, `FAILED_NO_SCANNER` -> `NO_SCANNER`, other code -> `FAILED` carrying the code; no hits and no code -> `Empty`; each `ScanBlock` maps to the expected `ScanAction` (including `PERMISSION_PERMANENT -> APP_SETTINGS`). Verify `:app:testDebugUnitTest` passes.

## 2. Scanner changes (ble/OsmoScanner.kt)

- [x] 2.1 Add `SCAN_WINDOW_MS = 4000` and `FAILED_NO_SCANNER = -1` to a companion object; keep the scan mode, the null filter and the class comment about not logging other devices unchanged. Verify by inspection that `SCAN_MODE_LOW_LATENCY` and `startScan(null, settings, cb)` are untouched.
- [x] 2.2 Add `onFailed(code: Int)` to `OsmoScanner.Listener`; call it with `FAILED_NO_SCANNER` from `start()` when `bluetoothLeScanner` is null and with the platform code from `onScanFailed`; keep the existing log lines. Verify by inspection that every `Listener` implementer (`MainActivity`) is updated and compiles.
- [x] 2.3 Record the start time and log `Scan: first camera after N ms` on the first camera hit and the elapsed time on the stop line; no device name or address is added to any log line. Verify by inspection of the log call sites.

## 3. Scan lifecycle and preflight (ui/MainActivity.kt)

- [x] 3.1 Replace the `postDelayed(..., 4000)` lambda in `startCameraScan` with a stored `Runnable` using `OsmoScanner.SCAN_WINDOW_MS` and a single `finishScan(scanner, failureCode)` as in design.md Decision 4; keep the `scanner !== s` guard, the `connecting` guard and the `autoPick` block byte-for-byte equivalent in behavior; remove the callback in `onDestroy`. Verify by inspection and that `lintDebug` passes.
- [x] 3.2 Implement `onFailed` in `MainActivity`: post to the main thread and call `finishScan` immediately, so a failed or scanner-less start does not wait for the timer. Verify by inspection that no code path starts a second timer for the same scan.
- [x] 3.3 Gather the Android facts (permissions granted, permanent denial via `shouldShowRequestPermissionRationale`, adapter enabled, `SDK_INT < 31` and `LocationManagerCompat.isLocationEnabled`) and route them through `ScanDiagnosis.preflight` in `startCameraScan`; do not start a scan when a block is returned. Verify by inspection that the permission request, the Bluetooth prompt and the pending-scan resume still work as before.
- [x] 3.4 Set the blocked status in `onRequestPermissionsResult` (denied once vs permanent; an empty result array counts as denied once), in the Cancel button of `promptEnableBluetooth`, and in the refused-enable branch of `enableBtLauncher`. Verify by inspection that the existing log lines remain.
- [x] 3.5 Wire the status actions: `ALLOW`, `ENABLE_BLUETOOTH`, `SCAN_AGAIN` re-enter `startCameraScan(select = true)`; `APP_SETTINGS` and `LOCATION_SETTINGS` open the system pages and set `settingsScan`; `onResume` consumes `settingsScan` and starts the scan only if preflight now passes. Verify by inspection that `pendingScan` is not reused and its two "busy" call sites are unchanged.
- [x] 3.6 Compute and render the status: `Scanning(discovered.size)` on start and from `rebuildCameraList` while scanning; `ScanDiagnosis.finish` at the end of `finishScan` using saved/in-range/new counts from the same rows `rebuildCameraList` builds; stop writing `selectorHint`. Verify by inspection that `selectorHint` has no remaining writers and the `cameras_in_range` format arguments are unchanged.

## 4. Dashboard status card (ui/RemoteDashboardView.kt)

- [x] 4.1 Add `scanStatusCard` after the scan button: indeterminate `LinearProgressIndicator` (hidden from accessibility), polite live-region status text, muted hint text, one action button; add `renderScanStatus(status: ScanStatus?)` and an `onScanAction: (ScanAction) -> Unit` callback; hide the card when `phase != STOPPED` without changing `render(...)`'s signature. Verify `:app:lintDebug` passes and `render()` callers are unchanged.
- [x] 4.2 Map `ScanStatus`/`ScanBlock`/`ScanAction` to string resources in one place (no resource ids in `core/`) and push the status from `MainActivity.renderDashboard`. Verify by inspection that each enum value has exactly one string mapping.

## 5. Strings and localization

- [x] 5.1 Add the strings listed in design.md Decision 7 to `values/strings.xml` as a new block, without `tools:ignore="MissingTranslation"`; remove `no_cameras_hint` everywhere (including `values-ru/additional_ui.xml`). Verify `grep` finds no remaining `no_cameras_hint` reference in `app/src`.
- [x] 5.2 Add translations of every new string to `values-de`, `values-es`, `values-uk`, `values-zh-rCN` (in `strings.xml`) and `values-ru` (in the file where the Russian scan strings live), keeping format specifiers (`%1$d`) identical. Verify `:app:lintDebug` reports no `MissingTranslation`, `StringFormatMatches` or `StringFormatInvalid` issue for them.

## 6. Final integration check

- [x] 6.1 Run `bash tools/build-debug.sh` and confirm unit tests, lint and assemble all pass with no new lint baseline entries.

## Manual device checks

These need a phone and a camera and are not part of automated acceptance.

- Scan with a camera on and awake: progress bar and the found count rise within the 4 s window, then a "N/M saved in range · K new" result.
- Scan with the camera off (and, separately, in standby): empty card with the hints; "Scan again" works and the camera is found after it is woken.
- Deny the permission once, then deny it with "don't ask again": the first offers Allow, the second offers app settings; returning from settings after granting starts the scan.
- Turn Bluetooth off: prompt, Cancel -> "Bluetooth is off" card with turn-on action; accept -> scan starts.
- Android 10 or 11 device with Location off: location card and settings action; returning with Location on starts the scan. On Android 12+ no location card appears.
- Tap the scan button six times quickly: after the throttled start the card explains Android's limit.
- Read the first scan's log lines to collect `first camera after N ms` for the 4 s window question in design.md.
- Check a screen reader announces status changes and the action button is reachable.
