# Proposal

## Why

On the remote dashboard, controls that cannot be used right now are simply dead: the code sets `isEnabled = false` on a button whose colors are fixed, so it looks normal and ignores taps, or it silently drops the tap behind an `if (!controlsLocked)` guard. A user facing a greyed (or normal-looking) "Shooting mode", "Quick switch" or "GPS transmission" button cannot tell whether the camera model lacks the feature, the R-SDK link is not bound yet, the camera is recording, the camera is busy or streaming, or the controls are touch-locked. Support questions of the form "the button does nothing" come from this.

## What Changes

- Add a pure decision function that, for every dashboard control, returns either "available" or exactly one machine-readable reason it is unavailable (touch lock, no camera, a livestream holding the camera's link, connecting, reconnecting, R-SDK link not ready, camera sleeping, recording, pre-recording, camera busy or streaming, no fresh camera status, model without the feature, GPS link active, scan already running, session already active).
- Make the existing availability booleans (`canScan`, `canDisconnect`, `canShutter`, quick switch, mode, GPS settings, group buttons) derive from that function so "enabled" and "has a reason" can never disagree.
- Replace dead disabled controls with "explainable" ones: they are drawn dimmed, and tapping or long-pressing them shows a short localized sentence naming the reason instead of doing nothing (or, for quick switch, instead of triggering sleep on long-press).
- Silent `if (!controlsLocked)` drops on the dashboard (camera cards, remote settings, battery history, phone lean, guide buttons) explain "controls are locked" in the same way.
- Split the mode-switch gate into a pure availability result with a reason, keeping the set of cameras/states that may switch mode identical.
- Add localized strings for each reason in all six locales (they are new strings, not the existing suppressed dashboard strings).
- Extend the JVM unit tests with a per-control, per-state reason table and a consistency check between reasons and the enabled booleans.

## Capabilities

### New Capabilities
- `camera-remote`: Behavior of the remote dashboard's camera controls, starting with when a control is available and how the app explains an unavailable one.

### Modified Capabilities

(none — `openspec/specs/` has no existing capability)

## Impact

- Code: `ui/RemoteDashboardControls.kt`, `ui/RemoteDashboardView.kt`, `ui/MainActivity.kt` (`renderDashboard` region and the dashboard callbacks), `rsdk/ShootingMode.kt`, `rsdk/GpsService.kt` (`RemoteBinder.modeChoices`), string resources in `values`, `values-de`, `-es`, `-ru`, `-uk`, `-zh-rCN`.
- `rsdk/RsdkController.kt` is reviewed but expected to stay unchanged: link readiness is already visible through `CameraLinks.Link.connected` and the binder's `target()`.
- Tests: `RemoteDashboardControlsTest`, `ShootingModeTest`.
- No change to camera protocol bytes, command sequences, or timing; no new permissions or dependencies.
- Ordering: depends on the behavior-preserving `split-main-activity` refactor landing first (see design.md, Dependencies).
