# Design

## Context

See proposal.md for motivation. Findings from the code at the time of writing (line numbers are in the `openspec-polish` worktree and will drift; line counts in the task brief were approximate):

- **The scan is a fixed timer.** `startCameraScan` (`ui/MainActivity.kt:1106-1137`) checks permissions, enables Bluetooth if needed, clears `discovered`, writes "Scanning…" into `selectorHint`, starts an `OsmoScanner` and posts a `postDelayed(..., 4000)` that stops it, rebuilds the list and honours the `--es pick` test hook. A newer scan makes the old timer a no-op through the `scanner !== s` guard (1126). `OsmoScanner` (`ble/OsmoScanner.kt:42-66`) scans with `SCAN_MODE_LOW_LATENCY` and no filter, and classifies in software (`:68-120`).
- **The scan UI is invisible.** `selectorGroup` (which contains `selectorHint` and `btnRescan`, `res/layout/activity_main.xml:71,113`) is set `GONE` at every place it is touched (`MainActivity.kt:523,1556,1568`). The only visible surface is `RemoteDashboardView`: the scan button (`RemoteDashboardView.kt:63,139,178`) is enabled/disabled and relabelled "Scanning…" in `render()` (`:298-301`, driven by `scanner?.isScanning()` at `MainActivity.kt:684`). The hint strings `scanning`, `no_cameras_hint`, `cameras_in_range` (`values/strings.xml:19-21`) are therefore written but never seen.
- **Failures are log-only.**
  - Permission denial: `onRequestPermissionsResult` only calls `logLine("Permissions denied — cannot scan.")` (`MainActivity.kt:1701-1706`), including after a permanent denial, when `requestPermissions` returns instantly with no dialog.
  - Bluetooth off: a dialog is shown (`promptEnableBluetooth`, `:1141-1157`); Cancel does nothing, and a refused system request only logs "Bluetooth still off — tap Rescan once it's on." (`enableBtLauncher`, `:193-197`).
  - `OsmoScanner.start()` with no LE scanner logs and returns (`OsmoScanner.kt:42-46`); `onScanFailed` sets `scanning = false` and logs (`:122-125`). In both cases the 4 s timer still runs and ends in the generic empty path.
  - Location services are never checked. On Android 10/11 (minSdk is 29; `requiredPerms()` returns `ACCESS_FINE_LOCATION` below API 31, `MainActivity.kt:1680-1685`) the platform returns no scan results when the Location setting is off. From API 31 the manifest declares `BLUETOOTH_SCAN` with `neverForLocation` (`AndroidManifest.xml:6-7`), so the setting does not matter there.
- **Empty result.** `rebuildCameraList` (`MainActivity.kt:1160-1180`) only sets the hidden hint to `no_cameras_hint`. The dashboard tray (`RemoteDashboardView.kt:268-296`) renders nothing for zero rows, so a user sees an empty gap above a "Find my cameras" button.
- **Activation state is only known after connect.** `activateState` (`MainActivity.kt:249-258`) and the "not activated" dialog (`:1646-1660`, strings `camera_not_activated_*`) exist only once a GATT link is up. A scan cannot know a camera is unactivated, so scan guidance can only be a generic hint.
- **Rescans.** The scan is also started automatically after a session ends (`:1549`), by App Shortcuts (`:865`, `:886`) and by test hooks (`:836,848`); the app does not scan on a plain launch (`:866`).
- **Platform limit.** Android allows an app roughly five scan starts per 30 seconds and reports further starts as `onScanFailed(6)` (`SCAN_FAILED_SCANNING_TOO_FREQUENTLY`, a public constant only from API 30, so code must use the literal 6 on API 29). With 4 s scans, a user tapping scan repeatedly can hit this.
- **Privacy rule already in force.** `OsmoScanner` never logs non-camera devices, only a count (`OsmoScanner.kt:11-20,103-109`). That stays.

## Goals / Non-Goals

**Goals:**
- Every scan produces a visible outcome on the screen the user is actually looking at: progress, result, empty-with-hints, or a specific blocked/failed state with a one-tap action.
- The decision "what does this outcome mean" is a pure function with JVM tests.
- Failures end the scan immediately.

**Non-Goals:**
- No new scanning modes (continuous, background, filtered, scan-by-MAC), no cancel control, no pull-to-refresh.
- No change to anything after a camera is chosen: pairing, GATT, DUML bytes, keepalive, timing.
- No removal of the dead `selectorGroup`/`btnRescan` layout (see Decision 8).
- No saved-camera range explanation (that is `explain-out-of-range-saved-cameras`).
- No change to the dashboard strings owned by the localization change, such as `dashboard_scan`.

## Decisions

### 1. Surface: a scan status card on the dashboard, not the hidden selector

The dashboard is the live screen. `RemoteDashboardView` gets a `scanStatusCard` inserted directly after the scan button (after `RemoteDashboardView.kt:139`): an indeterminate `LinearProgressIndicator` (Material is already a dependency, used for `connectBar`), a status text with `accessibilityLiveRegion = POLITE`, a muted hint text, and one action button. It is populated through a new `renderScanStatus(status: ScanStatus?)`, deliberately **not** by widening `render(...)`, whose signature other in-flight changes edit. The card hides itself when `phase != STOPPED` (a session holds the link) or when the status is `null`.

Alternative considered: toasts or a dialog per outcome. Rejected: toasts vanish, dialogs interrupt an action the user explicitly chose, and neither gives a persistent place for hints and a rescan button.

### 2. Outcome model is pure and lives in `core/`

New `core/ScanDiagnosis.kt` (no Android imports):

- `enum class ScanBlock { PERMISSION, PERMISSION_PERMANENT, BLUETOOTH_OFF, LOCATION_OFF, NO_SCANNER, THROTTLED, FAILED }`.
- `enum class ScanAction { ALLOW, APP_SETTINGS, ENABLE_BLUETOOTH, LOCATION_SETTINGS, SCAN_AGAIN }`, and `ScanBlock.action()`.
- `sealed interface ScanStatus`: `Scanning(found: Int)`, `Result(inRange: Int, saved: Int, new: Int)`, `Empty`, `Blocked(block: ScanBlock, code: Int?)`.
- `object ScanDiagnosis { fun preflight(...): ScanBlock?; fun finish(hits, savedInRange, saved, newCount, failureCode: Int?): ScanStatus; fun fromFailureCode(code: Int): ScanBlock }`.

Precedence for `preflight`: permission (permanent vs not) > Bluetooth off > location off (only when the caller says location is required and off) > none. For `finish`: any camera heard (`hits > 0`) is always a `Result`, even if `failureCode != null` (a late failure must not hide cameras already listed); otherwise a failure code maps through `fromFailureCode` (`6 -> THROTTLED`, `OsmoScanner.FAILED_NO_SCANNER -> NO_SCANNER`, anything else `FAILED` carrying the code); otherwise `Empty`.

The Android-only facts (permissions, adapter state, `LocationManagerCompat.isLocationEnabled`, `SDK_INT < 31`, `shouldShowRequestPermissionRationale`) are gathered in `MainActivity` and passed in as booleans, so the function is testable without a device. Resource ids are mapped from the enums in the UI layer only.

Alternative considered: encode this in `MainActivity` conditionals next to the existing checks. Rejected: that is where the silent paths came from, and it cannot be unit-tested.

### 3. Keep the 4 second window; name it and measure it

Decision: **keep 4 000 ms** for every scan. Reasons:
- Nothing in the repo or in the reports behind this change shows cameras being missed at 4 s; there is no hardware here to measure one. Changing a number without data is a guess.
- The same scan feeds auto-connect paths (App Shortcut, `--es pick`, post-session rescan) where a longer fixed wait directly delays connecting; a longer window would penalize the common case to help an unproven one.
- The new feedback fixes the real harm: a miss is now visible, explained, and one tap from a retry.
- Extending by restarting scans is worse than not extending: it spends the five-per-30-seconds budget (see Context).

Changes that do not alter the window: it becomes `OsmoScanner.SCAN_WINDOW_MS = 4000` used by the timer in `MainActivity`; the scanner records `SystemClock.elapsedRealtime()` at start and logs `Scan: first camera after N ms` on the first hit, and the stop line gains the elapsed time. Those log lines are the evidence for a later, data-based change (open question below). If that change is made it must stay bounded by a hard cap (not more than 10 s) and, being a single continuous scan, must not add scan starts.

### 4. Scan lifecycle: one finish path, early on failure

Replace the anonymous `postDelayed` lambda with a stored `Runnable` (`scanEnd`) and one `finishScan(s, failureCode)`:

1. Ignore if `scanner !== s` (newer scan) or already finished.
2. `main.removeCallbacks(scanEnd)`; `s.stop()`.
3. If `connecting` (auto-pick already connected) return, as today (`MainActivity.kt:1128`).
4. `rebuildCameraList()`; compute the `ScanStatus` via `ScanDiagnosis.finish` and render it; run the existing `autoPick` block unchanged.

`scanEnd` calls `finishScan(s, null)` at `SCAN_WINDOW_MS`. `OsmoScanner.Listener` gains `onFailed(code: Int)`; `OsmoScanner.start()` calls it with `FAILED_NO_SCANNER` when `bluetoothLeScanner` is null, and `onScanFailed` calls it with the platform code. `MainActivity.onFailed` hops to the main thread and calls `finishScan(s, code)`, so a failure ends the scan now, not 4 s later. `onDestroy` also removes the callback. Behavior otherwise preserved: scan starts, the 4 s end, `autoPick`, the `connecting` guard.

### 5. Progress count

`onHit` already calls `rebuildCameraList()` for each new device (`MainActivity.kt:2767-2770`). `rebuildCameraList` is extended to push `ScanStatus.Scanning(discovered.size)` to the dashboard while `scanner?.isScanning() == true`; it no longer writes `selectorHint`. Starting a scan pushes `Scanning(0)` immediately.

### 6. Preflight and blocked states

`startCameraScan` becomes: no adapter → `Blocked(NO_SCANNER)`-style message (reuses `no_bluetooth`); permissions → request, and the denial result (`onRequestPermissionsResult`, `:1701-1706`) sets `PERMISSION` or `PERMISSION_PERMANENT` by checking `ActivityCompat.shouldShowRequestPermissionRationale` for the denied permissions (false after a request means "don't ask again"; an empty result array, which the framework returns for an interrupted request, is treated as a plain denial); Bluetooth off → existing dialog, whose Cancel button and the refused-enable path of `enableBtLauncher` now set `BLUETOOTH_OFF` (the dialog stays, since the system prompt is the fastest fix); `SDK_INT < 31 && !LocationManagerCompat.isLocationEnabled(locationManager)` → `LOCATION_OFF`, no scan started.

Actions: `ALLOW` re-enters `startCameraScan`; `APP_SETTINGS` opens `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` for the package; `ENABLE_BLUETOOTH` re-runs the existing prompt; `LOCATION_SETTINGS` opens `Settings.ACTION_LOCATION_SOURCE_SETTINGS`; `SCAN_AGAIN` calls `startCameraScan(select = true)`. For the two settings actions a `settingsScan` flag is set; `onResume` consumes it and, if preflight now passes, starts the scan the user asked for (mirrors what `pendingScan` already does for the Bluetooth prompt). It is a separate field because `pendingScan != null` is used as a "busy" signal in `updateAppearanceIfIdle` and `renderFirstRunGuide` (`:320,464`).

### 7. Empty-state and hint copy

New strings (English values; each is added to all six locales in the same task): `scan_progress_found` ("Scanning… %1$d found"), `scan_empty_title` ("No cameras found"), `scan_empty_hints` (a bulleted text: camera is on and awake, press its power button because a sleeping camera may not advertise; a camera never activated must be activated once in DJI Mimo; stay close to the camera), `scan_again`, `scan_permission_needed`, `scan_permission_settings_hint`, `scan_allow`, `scan_open_app_settings`, `scan_bluetooth_off`, `scan_location_off` (explains Android 10 and 11 need the Location setting for Bluetooth scanning), `scan_open_location_settings`, `scan_failed_throttled`, `scan_failed_code` (`%1$d`). The result line reuses `cameras_in_range`; `scanning`, `turn_on`, `no_bluetooth`, `rescan` are reused as they are. `no_cameras_hint` is deleted from all locales (its only reader was the hidden hint), including `values-ru/additional_ui.xml`. These strings must not carry `tools:ignore="MissingTranslation"`; the existing `dashboard_*` suppressions are untouched.

Alternative considered: a dialog with troubleshooting. Rejected for the same reasons as Decision 1.

### 8. The hidden selector group stays for now

`selectorGroup`, `selectorHint` and `btnRescan` are dead UI today. Deleting them touches layout inflation and `renderLock` (`MainActivity.kt:1024`) and belongs with the activity refactor. This change only stops writing `selectorHint` so there is a single source of scan text; the field and the layout stay.

### 9. Accessibility

The status text is a polite live region; the action is a normal text button (focusable, labelled). The indeterminate indicator is marked `importantForAccessibility = no` because the text already says "Scanning…".

## Risks / Trade-offs

- [Location check false positives] `LocationManagerCompat.isLocationEnabled` could be wrong on exotic OEM builds → only blocks on API < 31 and the card offers the settings action rather than a dead end; if it proves wrong, removing the single check restores the old behavior.
- [Permanent-denial detection] `shouldShowRequestPermissionRationale` is false both after "don't ask again" and for some policy-managed devices → both want the same fix (app settings), so the misclassification is harmless.
- [Stale blocked card] the card could outlive its cause (user fixes Bluetooth from the shade) → every scan action re-runs preflight, and `onResume` resumes only when the settings flag is set; the card is informational until the next tap.
- [Merge conflicts] this change touches the most contested files; ordering is in Dependencies.
- [Empty hint after automatic rescans] the post-session rescan (`:1549`) may now show the empty card when the camera is asleep → accurate and dismissed by the next scan; not suppressed.
- [Hints are generic] a scan cannot know why a camera is silent; the copy lists causes without asserting one.

## Dependencies

Ordering for the integrator:

- **After `split-main-activity`.** This change edits `ui/MainActivity.kt`: `startCameraScan`, `promptEnableBluetooth`, `enableBtLauncher`, `onRequestPermissionsResult`, `rebuildCameraList`, `renderDashboard` (the `scanner?.isScanning()` argument at `:684` and the new status push), `onHit`, `onResume`, `onDestroy`, plus the `scanner`, `discovered` and `selectorHint` members. If the split extracts a scan controller, apply this change there; the symbols and behavior above move with it.
- **`split-camera-session`:** no overlap (`camera/CameraSession.kt` is not touched).
- **`explain-out-of-range-saved-cameras`:** overlaps in `startCameraScan` scan completion, `rebuildCameraList`, `renderDashboard` camera mapping and `RemoteDashboardView.Camera`. The end-of-scan path in this change is `finishScan`; the other change's range logic belongs inside the `rebuildCameraList` call it makes. Either order works if the second to land rebases onto `finishScan`.
- **`explain-remote-unavailable-controls`:** edits `RemoteDashboardView.render` and the `renderDashboard` region. This change adds a view and `renderScanStatus` in `RemoteDashboardView.kt` and leaves `render(...)`'s signature alone; expect a trivial textual merge near line 139.
- **Localization change:** shares `res/values*/strings.xml`; new keys are appended in a new block so edits to the `dashboard_*` block do not collide.
- `improve-action6-import-feedback`, `clarify-download-failures`: none.

## Open Questions

- Is 4 s enough for a sleeping camera? Answer with the new `first camera after N ms` log lines from real runs; if a window change is ever justified it stays a single bounded scan (cap 10 s) and needs no spec change beyond the number in "Bounded scan window".
