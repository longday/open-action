# Design: Explain out-of-range saved cameras

## Context

Line numbers below were verified in this worktree (MainActivity.kt 3035 lines).

**Where saved cameras are shown today.** `MainActivity.rebuildCameraList` (`ui/MainActivity.kt:1159-1180`) builds one `CamRow` per saved camera plus one per newly scanned camera. A saved row gets `inRange = c != null` and `device = c?.device` (`:1166-1168`), where `c` comes from the `discovered` map filled by `onHit` (`:2759-2770`). The rows feed two surfaces:

1. The dashboard camera tray (`RemoteDashboardView.render`, `ui/RemoteDashboardView.kt:267-296`), mapped in `renderDashboard` (`MainActivity.kt:680-682`) to `RemoteDashboardView.Camera(id, label, remembered, compatible, phase)` (`RemoteDashboardView.kt:22`). A saved card's sublabel is the fixed `dashboard_saved` ("Saved camera") whether the camera is in range or not (`:287`). Tap calls `onCamera` (`MainActivity.kt:510-522`), which for an R-SDK model calls `onCamRowGps`; long-press opens `manageDashboardCamera` (`:559-593`).
2. The selector list, `CameraListAdapter` (`ui/CameraListAdapter.kt`), whose rows show a 📶/🚫 icon (`:166`) and dim name text and icon to 50 % (`:170-172`). `selectorGroup` is hidden by `setupDashboard()` (`MainActivity.kt:523`, called at `:852`) and by `switchToSelector()` (`:1568`); no code path sets it VISIBLE. So at runtime the list is currently not on screen and the dashboard tray is the reachable surface.

**Correction to the brief.** The out-of-range row *can* be tapped: `CameraListAdapter.kt:120-123` routes every tap to `actions.onTap`, and `onCamRowClick` (`MainActivity.kt:1182-1198`) shows `camera_not_in_range` when `r.device == null` (`:1194-1196`). What is missing is not tappability but (a) any visible reason on the row, (b) a message that is specific about power and proximity, (c) any feedback on the tray, where tapping a saved but unseen camera silently starts a link attempt, and (d) a distinction between "not seen yet" and "not found".

**Scan state.** `startCameraScan` clears `discovered` (`:1118`), calls `rebuildCameraList()` (`:1121`) and only then `s.start()` (`:1122`), and stops after a fixed 4000 ms (`:1123-1136`). Before the first scan, and during every scan, every saved camera therefore reports `inRange = false`. The app does not scan on launch unless a shortcut or test hook asks (`:864-870`).

**Actions out of range today.**
- Stream tile/TalkBack action only when `model.livestream && device != null` (`CameraListAdapter.kt:176-181`); `onCamRowLivestream` re-checks and toasts (`MainActivity.kt:1210-1213`).
- GPS tile for any `model.gpsSync` row (`:178`, `:182`); `onCamRowGps` blocks only an *unsaved* row without a device (`MainActivity.kt:1224-1227`), so a saved unseen camera proceeds to `startGpsMode`, which starts the foreground service by MAC (`:1303-1305`, toast `dashboard_link_starting`). `GpsService` handles an unreachable camera with its own connection timeout (`rsdk/GpsService.kt:297`).
- Delete for any saved row (`CameraListAdapter.kt:179`, `:183`); the dashboard long-press menu offers move, reconnect-on-launch, wake and forget regardless of range (`MainActivity.kt:559-593`).

**Strings.** `camera_not_in_range` (`res/values/strings.xml:24`, all five locales; Russian lives in `values-ru/remote_ui.xml:126`) reads "isn't in range — turn it on, then Rescan". `cd_camera_status` is a static "camera range" (`strings.xml:213`, used at `item_camera.xml:138`). Per-feature resource files already exist per locale (`open_action_gps.xml`, `phone_lean.xml`, ...).

## Goals / Non-Goals

**Goals:**
- One pure, JVM-testable rule that turns "seen by scan?" + "scan phase" into IN_RANGE / SEARCHING / NOT_FOUND / UNKNOWN, used by both surfaces.
- Visible text for the state, TalkBack state description, and specific tap feedback.
- Make the actions-out-of-range matrix an explicit, tested rule instead of inline `if`s.

**Non-Goals:** see proposal.md Non-goals. Also: no change to when scans start, no new permission, no persistence.

## Decisions

### D1. State machine lives in `core/`, not in views
Add `core/SavedCameraAvailability.kt` (pure Kotlin, no Android types) with `enum ScanPhase { NOT_STARTED, RUNNING, COMPLETED }`, `enum Availability { IN_RANGE, SEARCHING, NOT_FOUND, UNKNOWN }` and `fun availability(seen: Boolean, scan: ScanPhase): Availability` (seen wins; otherwise RUNNING→SEARCHING, COMPLETED→NOT_FOUND, NOT_STARTED→UNKNOWN). Same file: `fun swipeTiles(saved, livestreamModel, gpsSyncModel, availability): Tiles(stream, gps, delete)` encoding the existing visibility rules (stream = livestreamModel && IN_RANGE; gps = gpsSyncModel; delete = saved), and `fun statusIcon(saved, availability): IN_RANGE | OUT_OF_RANGE | NONE` (see D5). Precedent: `core/SavedCameraOrder.kt`, tested in `core/SavedCameraOrderTest.kt`.
*Alternative:* compute in `CameraListAdapter`/`RemoteDashboardView`. Rejected: two surfaces would drift, and views are not JVM-testable (no androidTest).

### D2. Scan phase is tracked explicitly in the activity
`MainActivity` gains `scanPhase` set to RUNNING in `startCameraScan` *before* its first `rebuildCameraList()` (`:1121`), to COMPLETED in the 4 s runnable right after the `scanner !== s` staleness check (`:1125`) and before the `connecting` early return (`:1126`), and left as is otherwise. Not derived from `scanner.isScanning()`: at `:1121` the new scanner does not exist yet, so the first rebuild would see the previous phase. `rebuildCameraList` (already called at scan start, on every new hit `:2769`, and at scan end `:1128`) passes `scanPhase` through the helper. Not persisted: UNKNOWN again after process death, which matches "no scan since the app started".
*Alternative:* `OsmoScanner` emits a completion callback. Rejected: touches BLE code for no behavior gain and scan duration is owned by the activity.

### D3. `CamRow` carries the state; `inRange` stays
`CamRow` (`CameraListAdapter.kt:21-28`) gets `val availability: Availability`. `inRange` is kept because the header count `cameras_in_range` uses it (`MainActivity.kt:1178`). Unsaved rows are IN_RANGE. Because `CamRow` is a data class compared by `areContentsTheSame` (`:61`), a state change re-binds only that row.

### D4. Dashboard tray: sublabel by state
`RemoteDashboardView.Camera` gets an `availability` field (default IN_RANGE for unsaved/not applicable). The sublabel `when` (`RemoteDashboardView.kt:280-289`) keeps its order (incompatible → unsupported, link phases → connected/reconnecting/connecting) and replaces only `camera.remembered -> dashboard_saved` with: IN_RANGE → `saved_camera_state_in_range`, SEARCHING → `saved_camera_state_searching`, NOT_FOUND → `saved_camera_state_not_found`, UNKNOWN → existing `dashboard_saved`. The card cache key `rows != lastRows` (`:268`) already re-renders on field change. The tray keeps its 128 dp width; labels must fit on at most two lines at 12 sp (cards already `minimumHeight 72dp`).
*Alternative:* dim the card. Rejected: the spec requires state not to depend on opacity/icon alone.

### D5. Selector row: one extra text line and a state description
`item_camera.xml` gets `camState` (12sp, `osmo_muted`, gone by default) below `camName`. Shown for saved rows in IN_RANGE (`saved_camera_state_in_range`), SEARCHING (`saved_camera_state_searching`) and NOT_FOUND (`saved_camera_state_not_found`), gone for UNKNOWN and unsaved rows (the NEW tag already labels those). `onBindViewHolder` (`CameraListAdapter.kt:156-186`) also calls `ViewCompat.setStateDescription(h.card, …)` with the same text (`null` for unsaved/UNKNOWN). The status icon (`:166`, today in-range else out-of-range) becomes: in-range icon for IN_RANGE and unsaved rows, out-of-range icon for NOT_FOUND only, `View.INVISIBLE` (keeps the row's layout) with `importantForAccessibility = no` for SEARCHING and UNKNOWN; the choice is a pure `statusIcon(saved, availability)` in the core helper (IN_RANGE / OUT_OF_RANGE / NONE) so it is unit-tested. The existing 50 % dim stays but is applied only to NOT_FOUND, not to SEARCHING/UNKNOWN (so a scan no longer flashes every saved row grey).

### D6. Tap feedback
- Selector row tap (`onCamRowClick`, `MainActivity.kt:1182-1198`): lockout checks first (unchanged `:1184-1192`). Then by `r.availability`: IN_RANGE → `onCameraChosen(dev)` unchanged; SEARCHING → toast `saved_camera_searching_toast(name)`; NOT_FOUND/UNKNOWN → toast `camera_not_in_range(name)`. The helper stays the single place that decides which message, via a small pure `tapOutcome(availability)` (CONNECT / SEARCHING / EXPLAIN) so the branch is unit-tested.
- Tray tap (`onCamRowGps` → `startGpsMode`): behavior unchanged except the final toast (`MainActivity.kt:1305`): when the target's row is NOT_FOUND it is `saved_camera_trying_anyway(name)` instead of `dashboard_link_starting`. The lookup is `camRows.firstOrNull { it.mac == mac }?.availability` *inside* `startGpsMode`, so the permission-resume path (`pendingGpsTarget`, set in the permission branch just before the toast) and App Shortcut path (`:2776-2778`) get the same message. SEARCHING/UNKNOWN keep `dashboard_link_starting`; the camera may be reachable and nothing is known yet.
*Alternative considered:* block the tray tap when NOT_FOUND. Rejected: the scan window is 4 s and BLE adverts are missed; GPS reconnect-by-MAC is an existing, intentional feature (`GpsService` retries and times out itself).

### D7. Wording
`camera_not_in_range` is reworded in place in all six locale files (Russian in `values-ru/remote_ui.xml`): "%1$s wasn't found nearby. Make sure it is powered on and within Bluetooth range, then tap Rescan." The remaining call sites (`MainActivity.kt:1210-1213`, `:1224-1227`) are unreachable belt-and-braces guards and keep using it. New strings go into a new `saved_camera_range.xml` in `values/` and the five locale dirs, no `tools:ignore`:

| name | English |
|---|---|
| `saved_camera_state_in_range` | Saved · in range |
| `saved_camera_state_searching` | Saved · searching… |
| `saved_camera_state_not_found` | Saved · not found nearby |
| `saved_camera_searching_toast` | Still looking for %1$s — wait for the scan to finish. |
| `saved_camera_trying_anyway` | %1$s wasn't found in the last scan. Trying to connect anyway — make sure it is powered on and nearby. |

The row's `camState` line reuses the `saved_camera_state_*` strings (the "Saved ·" prefix is acceptable there; avoids a second string set). Existing `dashboard_saved` stays untouched (its translation/suppression belongs to the localization change).

### D8. Swipe actions out of range
No visibility change: the matrix already matches the spec (Stream needs `IN_RANGE`; GPS needs model support; Delete needs saved). The behavior change is that the matrix moves into `swipeTiles` (D1) and is exercised by tests, with `onBindViewHolder` consuming it for both tile visibility and the TalkBack `syncAction` calls (`CameraListAdapter.kt:176-183`), guaranteeing the "TalkBack mirrors tiles" requirement. Stream remains keyed on a live `device` being present, which equals IN_RANGE for saved rows.

## Dependencies

- **`split-main-activity` first.** This change edits MainActivity symbols that refactor will move: `rebuildCameraList`, `onCamRowClick`, `onCamRowGps`, `startGpsMode` (final toast), `startCameraScan` (scan phase set/complete, `postDelayed` block), `renderDashboard` (`RemoteDashboardView.Camera` mapping), and the new `scanPhase` field. Rebase onto wherever the split puts the scan/list/GPS-start code; the logic is unchanged.
- **`split-camera-session`:** not touched.
- **`improve-camera-scan-feedback`** edits the same MainActivity scan code (`startCameraScan`, `rebuildCameraList`, `onHit`, `renderDashboard`) and `RemoteDashboardView`. Land it first (or rebase this change on it): if it introduces its own scan-state variable, `scanPhase` here must be derived from that instead of adding a second one. This change adds no scan lifecycle of its own beyond RUNNING/COMPLETED.
- **`explain-remote-unavailable-controls`** rewrites the tray card listeners (`RemoteDashboardView.kt:291-292`); this change only touches the card sublabel (`:280-289`) and the `Camera` data class, so apply it after that change.
- Shares `ui/RemoteDashboardView.kt` (`Camera`, tray sublabel) and `res/layout/item_camera.xml`/`CameraListAdapter.kt` with other UI-polish changes if any exist; integrator should order by file. Strings use a new file per locale, so there is no overlap with the localization change, which edits `strings.xml` dashboard entries; the only shared line is `camera_not_in_range` (`strings.xml:24`; `remote_ui.xml:126` for ru), which that change does not own.

## Risks / Trade-offs

- [Scan failure shown as "not found"] `OsmoScanner.onScanFailed` only logs (`ble/OsmoScanner.kt:122`), so a failed scan completes as COMPLETED and labels cameras NOT_FOUND → the tap message says "rescan", which is still the right action; reporting scan errors is out of scope.
- [Phase never resets] UNKNOWN is shown only until the first scan completes; after that, rows never go back to neutral → matches "since the app started"; a rescan re-enters SEARCHING.
- [Flicker on rescan] `discovered` is cleared at scan start (`:1118`), so previously seen cameras go SEARCHING → IN_RANGE during a rescan. Same flip as today (🚫 → 📶) but now neutral text instead of "not found".
- [Longer sublabel in 128 dp tray cards] "Saved · not found nearby" may wrap in German/Russian → cards already allow growth (`minimumHeight`, no `maxLines` on the sublabel); verify on device.
- [Hidden selector list] The list is not currently reachable (see Context), so row-level work is verified by JVM tests and inspection only → implement it so it is correct if the list returns; do not re-enable it here.

## Open Questions

- Should the hidden selector list (`selectorGroup`, `CameraListAdapter`) be removed rather than polished? Answering does not change this change's specs, since the requirements are written per surface; the row tasks can be dropped if it is deleted first.
- Should NOT_FOUND tray cards also offer a one-tap "Rescan" hint? Treated as out of scope (non-goal: no new actions).
