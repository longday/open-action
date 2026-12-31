# Proposal: Explain out-of-range saved cameras

## Why

A saved camera that the last Bluetooth scan did not see looks "broken": the row is dimmed to 50 % with a crossed-out signal icon and nothing says why. Tapping it gives a one-line toast, and the swipe tray still offers actions without saying which of them need the camera nearby. A camera that is simply switched off, asleep or in another room is the most common state, so the app should say so plainly and in every supported language.

The current UI also cannot tell "not seen yet" from "not found": before any scan has run, and for the whole of a running scan, every saved camera is rendered as out of range, even though the scan window is only a few seconds long.

## What Changes

- Saved cameras get an explicit availability state with a visible text label, not only dimming and an icon: in range, searching (a scan is running), not found nearby (a scan finished without seeing it). Before the first scan the label stays neutral. Out-of-range icon and dimming apply only to not found; searching and unknown rows show no status icon.
- Tapping a saved camera that was not found explains that the camera must be powered on and within Bluetooth range, then to rescan. Tapping while a scan is still running says the search is in progress.
- A saved, R-SDK-capable camera that was not found stays tappable for the existing GPS-sync/remote link attempt; the "connecting" toast is replaced by one that says the camera was not found and that the app is trying anyway.
- Swipe and long-press actions out of range are specified: Livestream needs a camera in range and stays absent; GPS sync, Delete, reorder, reconnect-on-launch and wake keep working; direct invocation of an action that needs range explains why it cannot run.
- Accessibility: each saved camera exposes its availability state to TalkBack.
- New and reworded user-facing strings ship with translations in `values-de`, `-es`, `-ru`, `-uk`, `-zh-rCN`.

## Capabilities

### New Capabilities

- `saved-cameras`: how a saved camera's availability (in range, searching, not found nearby) is shown, what tapping it does and says, and which row and tray actions are offered while it is out of range.

### Modified Capabilities

(none: `openspec/specs/` has no existing capability)

## Impact

- Code: `ui/MainActivity.kt` (`rebuildCameraList`, `onCamRowClick`, `onCamRowGps`, `startGpsMode`, scan completion in `startCameraScan`, dashboard camera mapping in `renderDashboard`), `ui/CameraListAdapter.kt` (`CamRow`, `onBindViewHolder`), `ui/RemoteDashboardView.kt` (`Camera`, tray card label), `res/layout/item_camera.xml`, a new pure helper under `core/`, new unit tests under `app/src/test/.../core/`, one new resource file per locale and the reworded `camera_not_in_range`.
- No camera protocol bytes, command sequences or timings change; no scan duration change.
- Depends on `split-main-activity` landing first (see design.md, Dependencies).

## Non-goals

- Changing the 4 s scan window or adding background/continuous scanning.
- Showing signal strength, last-seen time or any new persisted per-camera data.
- Auto-waking, auto-rescanning on tap, or blocking GPS-sync attempts on a camera that was not found.
- Redesigning the camera selector, the dashboard tray or the swipe tray; adding new swipe actions.
- Translating other existing dashboard strings (handled by the localization change).
