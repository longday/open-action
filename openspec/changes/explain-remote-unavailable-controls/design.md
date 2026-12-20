# Design

## Context

Observed in the current code (paths relative to `app/src/main/java/dev/konraditurbe/osmosis/`; line numbers are for the tree this change was planned against):

- `ui/RemoteDashboardControls.kt:6-27` is a pure value type. `from(phase, telemetry, controlReady, scanning)` yields `canScan`, `canDisconnect`, `canShutter`, `showExplicitStop`, `start`, `photoMode`. It carries no reason and does not know about the touch lock, quick switch, mode or GPS settings.
- The rest of the availability logic is scattered inside `ui/RemoteDashboardView.kt`:
  - `scan.isEnabled`, `shutter.isEnabled`, `stop.isEnabled`, `disconnect.isEnabled` at 300, 340, 351, 352, each `&& !controlsLocked`.
  - `quickSwitch.isEnabled = !controlsLocked && controlReady && connected && state.recording != true && !state.preRecording` at 337 (long-press sleep at 165 is on the same view).
  - `renderModeSetting(editable)` at 261 and `renderGpsSetting(label, editable)` at 263-266, fed from `ui/MainActivity.kt:677-678` (`modeChoices(target).isNotEmpty()`, `!GpsSyncState.locked`).
  - `groupStart/groupStop` at 199-200, camera cards at 299, `remoteSettings`/`batteryHistory` at 192-193 (touch lock).
- A disabled control gives no feedback. `button()` (`RemoteDashboardView.kt:374-381`) fixes the text color with `setTextColor(content)` and replaces the background, so `isEnabled = false` has no visible effect except on the shutter, which sets `alpha = .45f` itself (341). Disabled Android views also do not deliver click or long-click events, so no listener can explain anything.
- Guarded clicks drop silently: `if (!controlsLocked) ...` at 53, 56, 81, 84, 120, 128, 164-165, 168-169, 178-184, 291-292, 349.
- The mode gate is opaque: `GpsService.RemoteBinder.modeChoices` (`rsdk/GpsService.kt:499-507`) returns an empty list for five different causes (no/old link, sleep pending, link not ready, `ShootingMode.canSwitch` false, model without choices), and `ShootingMode.canSwitch` (`rsdk/ShootingMode.kt:19-22`) conflates "no fresh status" with "status busy/streaming (`status` outside 0..2, `mode` 0x1A/0x23)".
- A livestream owns the same BLE link: `MainActivity.onCamRowGps` (~1227-1235) asks to stop it before starting GPS sync, and `onCamRowClick`/`onCamRowLivestream` toast `rtmp_stop_first` (~1190, ~1206). While `rtmpBusy || rtmpStreaming` (`MainActivity.kt:1438-1439`) there is no R-SDK session, so `phase == STOPPED` and no `RemoteStatus` telemetry exists; a "camera busy/streaming" reason derived from telemetry is unreachable there and the dashboard would currently say only "no camera". `renderLock()` (`MainActivity.kt:997`) updates the banner on every RTMP transition but does not re-render the dashboard.
- Precedent for explanations already exists: tapping an unsupported camera card toasts `dashboard_unsupported` (`MainActivity.kt:501-503`), the camera-limit toast at 507-509, and the group dialog explains per-camera skips (`dashboard_group_unavailable`, `dashboard_group_video_only`).
- Dashboard strings live in `values/strings.xml:238-250` with `tools:ignore="MissingTranslation"`; per-feature translated strings live in their own files (`highlight.xml`, `phone_lean.xml`, `battery_history.xml`, `open_action_gps.xml`) in each locale folder.
- `RsdkController.requestX` already returns `false` when `connected` is false (`rsdk/RsdkController.kt:72-98`), but `connected` is private and the dashboard's readiness signal is `RemoteBinder.target()` (`GpsService.kt:424`, `links.ready(currentKey)`), which becomes the `controlReady` flag. No new readiness plumbing is needed.

## Goals / Non-Goals

**Goals:**
- One pure function is the single source of truth for "is this control available, and if not, why", covering every dashboard control that can be unavailable.
- The enabled state and the reason cannot diverge; the old booleans are derived from the same function.
- Unavailable controls remain tappable so they can explain themselves; they look unavailable.
- The set of states in which each control is available is bit-for-bit what it is today.

**Non-Goals:**
- No new controls, no un-hiding of the Highlight and Stop buttons (they stay hidden when unavailable; showing them dimmed would be a layout change, not a clarification).
- No change to which commands are sent, to R-SDK frame bytes, command sequences, or timing (`RsdkController` is not modified).
- No relaxation of any gate (for example allowing mode switch on text-only status, or GPS cadence change while connected).
- No per-failure explanation of a command that was accepted as available but then not sent (that remains the generic `remote_not_sent` toast).
- Not rewriting the existing suppressed dashboard strings; the localization change owns that.
- No new RTMP gate: scan is not gated by RTMP today (`MainActivity.kt:1106-1131`) and card taps keep their existing stop-first confirmation (`onCamRowGps` ~1227-1235, `rtmp_stop_first`). This change only explains controls that are already unavailable. Two different "streaming" reasons exist and stay distinct: LIVESTREAM_HOLDS_LINK (the app's RTMP session owns the link, no R-SDK session) and CAMERA_BUSY (an R-SDK session exists and the camera's own fresh status reports busy/streaming, as `ShootingMode.canSwitch` tests).

## Decisions

### D1. Reason model lives next to the existing controls type

In `ui/RemoteDashboardControls.kt` add:

- `enum class RemoteControl { SCAN, DISCONNECT, SHUTTER, STOP, QUICK_SWITCH, MODE, GPS_SETTINGS, GROUP_START, GROUP_STOP, TOUCH_GUARDED }` (`TOUCH_GUARDED` covers camera cards, remote settings, battery history, phone lean, guide buttons, which can only be blocked by the touch lock).
- `enum class UnavailableReason { TOUCH_LOCKED, LIVESTREAM_HOLDS_LINK, NO_CAMERA, CONNECTING, RECONNECTING, LINK_NOT_READY, SLEEPING, MODEL_LACKS_FEATURE, NO_FRESH_STATUS, CAMERA_BUSY, RECORDING, PRE_RECORDING, SESSION_ACTIVE, SCAN_RUNNING, GPS_LINK_ACTIVE }`.
- `fun reason(control: RemoteControl, inputs: Inputs): UnavailableReason?` where `Inputs(phase, telemetry, controlReady, scanning, touchLocked, modeSwitch, livestreamActive)` and `livestreamActive = rtmpBusy || rtmpStreaming` supplied by `MainActivity`. `from(...)` gains explicit `touchLocked`, `modeSwitch` and `livestreamActive` parameters (existing test call sites are updated to pass them) and sets `canScan = reason(SCAN) == null` etc., so the old fields remain for existing tests and for `start/photoMode/showExplicitStop`.
- Precedence is a fixed shared order applied inside the function: touch lock, then LIVESTREAM_HOLDS_LINK (only for SHUTTER, QUICK_SWITCH and MODE, and only when `phase == STOPPED && livestreamActive`; with any R-SDK phase other than STOPPED the livestream flag is ignored because the two cannot coexist and the phase reason is the truth), then phase (STOPPED → NO_CAMERA, STARTING → CONNECTING, RECONNECTING → RECONNECTING), then LINK_NOT_READY (`phase == ACTIVE && !controlReady`), then the control's own causes. Controls that are allowed outside an active session (SCAN, DISCONNECT, GPS_SETTINGS) skip the phase step and use their own: SCAN → SESSION_ACTIVE then SCAN_RUNNING; DISCONNECT → NO_CAMERA (it ends an R-SDK session, which a livestream is not); GPS_SETTINGS → GPS_LINK_ACTIVE. SCAN's availability and the camera-card confirmation flow are unaffected by `livestreamActive`.

Alternatives: (a) a free `when` in the view, rejected because it is not JVM-testable (the view needs a `Context`); (b) returning a `@StringRes` from the function, rejected because it makes the pure logic depend on `R` and cannot assert on meaning. The view maps `UnavailableReason` to a string with an exhaustive `when`, so a new reason cannot be added without a message (compile error).

Quick switch rule mirrors `RemoteDashboardView.kt:337` exactly: unavailable when `phase != ACTIVE` (via phase step), `!controlReady`, `recording == true` → RECORDING, `preRecording` → PRE_RECORDING. `recording == null` stays available (today's behavior). Sleep (long-press on quick switch) reuses QUICK_SWITCH's reason.

Shutter keeps `ACTIVE && controlReady`; `recording`, photo mode, and sleep-pending do not make it unavailable (they do not today). GROUP_START/STOP: `TOUCH_LOCKED` only (visibility remains `renderGroup`); STOP likewise.

### D2. Mode-switch gate becomes a pure availability result

In `rsdk/ShootingMode.kt` add `enum class SwitchAvailability { AVAILABLE, NO_LINK, SLEEPING, MODEL_UNSUPPORTED, NO_FRESH_STATUS, BUSY }` and a companion `availability(linkReady, sleepPending, model, status, receivedAtMs, nowMs)`. Order: not ready → NO_LINK; sleep → SLEEPING; `choices(model).isEmpty()` → MODEL_UNSUPPORTED; status null/stale (`nowMs - receivedAtMs !in 0..4000`) → NO_FRESH_STATUS; `status.status !in 0..2 || mode in {0x1A, 0x23}` → BUSY; else AVAILABLE. `canSwitch` keeps its public behavior (it can delegate, or be removed if no other caller; `lsp` references decide). `RemoteBinder.modeChoices` (`GpsService.kt:499-507`) becomes `if (modeAvailability(key) == AVAILABLE) choices else empty` and a new `internal fun modeAvailability(key: CameraLinks.Key?)` exposes the enum to `MainActivity`. The set of states in which `modeChoices` is non-empty is unchanged: each old early return maps onto a non-AVAILABLE value and vice versa. MODEL_UNSUPPORTED is tested before staleness because no status can ever fix it.

Alternative: pass `modeChoices.isEmpty()` plus a separate "why" lookup. Rejected: two sources of truth, and the why would be recomputed from state that may have moved between calls.

### D3. View: soft-disable instead of `isEnabled = false`

`RemoteDashboardView` keeps an identity map `View → UnavailableReason?` filled by one `applyAvailability(inputs)` pass at the end of `render()` (and by `setTouchLocked`, which today calls `onLockChanged()` → `renderDashboard()` at `MainActivity.kt:489`, so a re-render already happens; the view also caches the last inputs so the lock toggle re-applies immediately).

For a blocked view: `alpha = .45f`, `ViewCompat.setStateDescription(view, message)`, `isEnabled` stays true so click/long-click reach the listener. Listeners are installed once, in the constructor, as `explainOr(view) { action }`: if the view has a reason, show it; otherwise run the action. For an available view: `alpha = 1f`, state description cleared. The shutter's bespoke alpha at 341 is subsumed. `quickSwitch`'s long-click listener becomes `explainOr(quickSwitch) { onSleep() }` and always returns true as today.

Explanations are shown with a single reusable `Toast` (cancel previous, `LENGTH_SHORT`), created in the view with its own `Context`, which keeps `MainActivity` unchanged for the display path. Considered and rejected: `View.setTooltipText` (never shows on a disabled view, and conflicts with the quick-switch long-press action); a `Snackbar` (needs a coordinator/Material dependency the views-only UI does not use).

Touch-lock guards (`if (!controlsLocked) ...`) are rewritten through the same helper with `TOUCH_GUARDED`, so they show `TOUCH_LOCKED` instead of nothing. The lock control and `renderHighlight` visibility logic keep their current behavior. `touchLock` stays outside the helper; its long-press still toggles the lock.

### D4. Message text

New file `res/values*/remote_unavailable.xml` in all six locales (default, `de`, `es`, `ru`, `uk`, `zh-rCN`), no `tools:ignore`. One string per reason, phrased as a short sentence that says what to do when something can be done:

| Reason | English message |
|---|---|
| TOUCH_LOCKED | Controls are locked. Hold the lock button to unlock. |
| LIVESTREAM_HOLDS_LINK | A livestream is using the camera's link. Stop it from the banner first. |
| NO_CAMERA | No camera is connected. |
| CONNECTING | The camera is still connecting. |
| RECONNECTING | Reconnecting to the camera. |
| LINK_NOT_READY | The remote link to the camera is not ready yet. |
| SLEEPING | The camera is going to sleep. |
| MODEL_LACKS_FEATURE | This camera model does not support this from the app. |
| NO_FRESH_STATUS | Waiting for the camera to report its status. |
| CAMERA_BUSY | The camera is busy or streaming. |
| RECORDING | Not available while recording. |
| PRE_RECORDING | Not available during pre-recording. |
| SESSION_ACTIVE | Disconnect the current camera first. |
| SCAN_RUNNING | A scan is already running. |
| GPS_LINK_ACTIVE | Disconnect the camera to change the GPS rate. |

The TOUCH_LOCKED sentence should match each locale's existing wording for the lock button (`dashboard_hold_lock` / `dashboard_hold_unlock`). Final wording is the implementer's, bound by the "says why / what to do" rule above.

### D5. `RsdkController` untouched

Link readiness for the dashboard already comes from `CameraLinks.Link.connected` via `RemoteBinder.target()`; adding a public flag on `RsdkController` would duplicate it. If the implementer finds a case where `controlReady` and the controller's own `connected` diverge, record it in the change instead of widening this one.

## Dependencies

- Must land after `split-main-activity` (behavior-preserving). This change touches in `ui/MainActivity.kt`: the tail of `renderDashboard` (the `view.renderModeSetting`, `view.renderGpsSetting`, `view.render(...)` calls at ~676-683, which change signature to pass `modeAvailability` and drop the `editable` booleans) and nothing else on the display path. If `renderDashboard` has moved to another file after the split, edit it there.
- Also in `ui/MainActivity.kt`: `renderDashboard` passes `rtmpBusy || rtmpStreaming` into `render`, and the RTMP transitions (`rtmpListenerFor` `onStreaming`/`onDone`, `startRtmp`) must trigger `renderDashboard()` (for example by calling it at the end of `renderLock()`), since they currently only call `renderLock()`. Symbols: `rtmpBusy`, `rtmpStreaming`, `renderLock`, `rtmpListenerFor`.
- Touches in `rsdk/GpsService.kt`: `RemoteBinder.modeChoices` and one new `modeAvailability`. `GpsService` is not part of the `CameraSession.kt` split, so there is no ordering constraint with `split-camera-session`.
- Does not touch `CameraSession.kt`.
- Other changes that edit `RemoteDashboardView.kt` (a possible reader of `onCamera`/camera cards, for example a saved-camera-range change) should land before or be rebased on this change, because the listener installation for cards at 291-292 is rewritten here.

## Risks / Trade-offs

- [Dimmed but tappable controls could be mistaken for working ones] → tap always explains, state description is set for TalkBack, alpha matches the shutter's existing 0.45.
- [Reason/availability drift in future edits] → booleans derive from `reason()`; a test enumerates the full input grid and compares against a copy of today's formulas.
- [Refactoring `modeChoices` could change which states may switch mode, and an accidental widening would send a mode command at a bad time] → availability is computed by the pure function over the same inputs in the same short-circuit semantics; `ShootingModeTest` compares `availability == AVAILABLE` to the old `canSwitch && choices.nonEmpty()` over a grid of status/age/model inputs.
- [Toast spam on repeated taps] → one reusable `Toast`, cancelled before each show.
- [`RemoteControl.TOUCH_GUARDED` is a blunt bucket] → acceptable: those controls have no other availability rule today; adding one later means adding an enum value, not new plumbing.
- [Translations of new strings are machine-quality] → short sentences, reviewed in the manual device pass.

## Open Questions

- None that change the specs or tasks. The exact English wording in D4 may be tuned during implementation.
