# Tasks

## 1. Pure reason model

- [x] 1.1 In `ui/RemoteDashboardControls.kt` add `RemoteControl`, `UnavailableReason` and `reason(control, inputs)` per design D1, and derive `canScan`, `canDisconnect`, `canShutter` from it. Verify with `RemoteDashboardControlsTest` (task 1.3).
- [x] 1.2 Add `SwitchAvailability` and `ShootingMode.availability(...)` in `rsdk/ShootingMode.kt` per design D2; run `lsp` references on `canSwitch` and keep or delete it depending on remaining callers. Verify with `ShootingModeTest` (task 1.4).
- [x] 1.3 Extend `app/src/test/.../ui/RemoteDashboardControlsTest.kt`: (a) a per-control table of reasons for STOPPED/STARTING/RECONNECTING/ACTIVE phases, link ready and not ready, recording true/false/null, pre-recording, scanning, touch lock; (b) precedence cases (touch lock over no camera; touch lock over livestream; link-not-ready over recording; session-active over scan-running); (b2) STOPPED + `livestreamActive` gives LIVESTREAM_HOLDS_LINK for shutter, quick switch and mode but not for scan, disconnect or GPS settings, STOPPED without livestream gives NO_CAMERA, and an ACTIVE session ignores the flag; (c) a grid test over phase × controlReady × scanning × recording × preRecording × touchLocked × modeSwitch × livestreamActive asserting each old boolean and each enabled expression equals a test-local copy of today's formulas (`RemoteDashboardView.kt:299-352`, `261`, `265`) and that reason is null exactly when that expression is true; update existing assertions to the new `from` signature. Verify with `./gradlew :app:testDebugUnitTest --tests '*RemoteDashboardControlsTest'` run by the integrator.
- [x] 1.4 Extend `app/src/test/.../rsdk/ShootingModeTest.kt`: one case per `SwitchAvailability` value, the MODEL_UNSUPPORTED-before-stale ordering, and a grid over link/sleep/model/status/age asserting `availability == AVAILABLE` equals the old `canSwitch(...) && choices(model).isNotEmpty() && linkReady && !sleepPending`.
- [x] 1.5 Make `RemoteBinder.modeChoices` (`rsdk/GpsService.kt`) delegate to the new availability and add `internal fun modeAvailability(key)`; verify by code inspection that no early return was widened and that existing callers (`MainActivity.chooseShootingMode`, `requestMode`) still compile unchanged.

## 2. Dashboard view

- [x] 2.1 In `ui/RemoteDashboardView.kt` replace `isEnabled`-based availability with the soft-disable helper (dimmed alpha .45, `ViewCompat.setStateDescription`, enabled stays true) and one `applyAvailability(inputs)` pass; remove the shutter's private alpha branch. Verify by code inspection that no dashboard control still toggles `isEnabled` for availability.
- [x] 2.2 Install click and long-click listeners through the explain-or-act helper for scan, disconnect, shutter, stop, quick switch (including the long-press sleep path), mode, GPS settings, group start/stop; verify by inspection that every action is reachable only when `reason == null`.
- [x] 2.3 Route the remaining `if (!controlsLocked)` guards (camera cards including their long-press manage action, remote settings, battery history, phone lean, guide buttons) through the helper with the touch-lock reason; verify no silent `if (!controlsLocked)` drop remains in the file (`grep` finds none outside the lock control itself).
- [x] 2.4 Cache the last inputs so `setTouchLocked` re-applies availability immediately, and show messages with one reusable `Toast`; verify by inspection that rapid taps cancel the previous toast.
- [x] 2.5 Update `renderModeSetting`/`renderGpsSetting` signatures and the three call sites at the end of `renderDashboard` in `ui/MainActivity.kt` (or wherever it lives after `split-main-activity`) to pass `modeAvailability(target)` instead of `editable` booleans; verify the project compiles in the integrator's `bash tools/build-debug.sh`.
- [x] 2.6 Pass `rtmpBusy || rtmpStreaming` from `MainActivity.renderDashboard` into the render inputs and make RTMP state transitions (`startRtmp`, `onStreaming`, `onDone`) re-render the dashboard (e.g. `renderDashboard()` at the end of `renderLock()`); verify by inspection that every write to `rtmpBusy`/`rtmpStreaming` is followed by a dashboard render, and that scan and `onCamRowGps`'s confirmation dialog are unchanged.

## 3. Strings and localization

- [x] 3.1 Add one string per `UnavailableReason` to new `res/values/remote_unavailable.xml` and the matching files in `values-de`, `-es`, `-ru`, `-uk`, `-zh-rCN`, without `tools:ignore`; add the exhaustive `when` mapping in the view. Verify `:app:lintDebug` reports no `MissingTranslation` for them.

## 4. Integration

- [x] 4.1 Run `bash tools/build-debug.sh` (unit tests, lint, assemble) once and confirm all three pass.
- [x] 4.2 Review the diff to confirm no change under `duml/`, `ble/`, `rsdk/RsdkController.kt`, `rsdk/RsdkProtocol.kt` and no change to which states enable a control.

## Manual device checks

- With an Action 6 connected and idle, quick switch, shooting mode, shutter are tappable; with the camera recording, tapping quick switch shows the recording message and long-pressing it shows the same message and does not open the sleep dialog.
- Immediately after connecting (before status arrives) tapping the shooting-mode control explains that it is waiting for status; after the camera streams or is busy it says busy/streaming.
- If an RTMP session is available in a test harness (the selector stays hidden), check that shutter, quick switch and shooting mode explain the livestream while it runs and say no camera is connected after it ends. Tapping a camera card during the stream still shows the stop-the-livestream confirmation.
- With a camera session active, tapping GPS transmission says to disconnect first; with none, it opens the rate dialog.
- Turn the touch lock on: tapping any card, remote settings, battery history, phone lean, scan or shutter shows the lock message; long-press on the lock control unlocks.
- Switch the phone language to German, Spanish, Russian, Ukrainian, Simplified Chinese and confirm the messages are translated and fit on screen.
- With TalkBack on, an unavailable control announces its reason as state text.
