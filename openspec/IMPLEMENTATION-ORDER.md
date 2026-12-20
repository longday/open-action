# Implementation order for the 11 open changes

Planning document, not an OpenSpec change. It lives in `openspec/` (not `openspec/changes/`) so the CLI does not read it as a change. Derived from every change's `proposal.md` Impact, `design.md` Dependencies and `tasks.md`, plus a check of the source (`MainActivity.kt`, `HttpClient.kt`, resource files) where the artifacts disagreed. No change artifact was edited.

Paths below are relative to `app/src/main/java/dev/konraditurbe/osmosis/` unless they start with `res/`, `app/`, `openspec/` or are bare repo files. "After split" means the file the symbol lives in once `split-main-activity` has merged (`ui/main/…`).

## 1. Dependency table

Edge kinds. **hard**: one change needs the other's output, or edits the same symbol, so the order is forced. **ordered (same file)**: both edit the same file, in different regions; an order is fixed so each later change is written against the earlier one's result. Every shared source/resource file after the split is listed in §1.1 with the order picked, and the edges are counted in the waves and critical path. Ordered edges are cheap to relax (disjoint regions: parallel development, merge in the stated order, trivial rebase), hard edges are not.

String resources: to remove accidental conflicts, **each change puts its new strings in its own per-change XML file** in every locale folder (like capability, out-of-range and remote-unavailable already do). This file overrides the "append to `strings.xml`" wording in the other changes' tasks: `surface-swallowed-errors` -> `gps_failures.xml` (Russian too, not `remote_ui.xml`), `improve-camera-scan-feedback` -> `scan_feedback.xml`, `clarify-download-failures` -> `download_failures.xml`, `improve-action6-import-feedback` -> `action6_import_feedback.xml`. Only edits to *existing* keys stay in place (translate's dashboard block, out-of-range's `camera_not_in_range`, scan-feedback's deletion of `no_cameras_hint`).

| Change (tasks) | Source files touched | Depends on | Reason |
|---|---|---|---|
| `split-camera-session` (22) | `camera/CameraSession.kt` + 15 new `camera/*.kt`; `net/DumlTransport.kt` (+`u32le`), `net/DumlSession.kt`; KDoc in `core/CameraFile.kt`, `drone/DroneManifest.kt`, `docs/01-protocol-map.md`, `tools/hexdump_to_bin.py`; ~21 `camera/*` tests | none | No other change touches `CameraSession.kt`, `DumlSession.kt`, `DumlTransport.kt`. `MainActivity.kt` keeps `CameraSession(::logLine, port, tcpPoke)` and the three `CameraSession.debug*` flags, so it does not collide with the main-activity split (checked: no shared file). Nothing waits on it. |
| `split-main-activity` (42 + 13 manual) | `ui/MainActivity.kt` -> ~30 new `ui/main/*.kt`; 3 new tests; no resources, no manifest | none | Foundation for every change that edits main-screen symbols (all 7 below). |
| `translate-dashboard-strings` (10) | `res/values/strings.xml` (dashboard block, `xmlns:tools`), `res/values-{de,es,uk,zh-rCN}/strings.xml`, `res/values-ru/additional_ui.xml`, `app/build.gradle` (lint `error 'MissingTranslation'`), new `core/StringResourcesTest.kt` | none | No Kotlin. Land first among string-adding changes: it turns completeness into a unit test and a lint error, so every later change is checked from its first commit (its own design says "apply after this one or rebase"). |
| `surface-swallowed-errors` (25) | new `core/FailureLog.kt`; `core/FileLog.kt`, `core/BatteryHistory.kt`; `ble/GattClient.kt`, `ble/OsmoScanner.kt` (`stop()` catch only), `ble/CameraWakeAdvertiser.kt`; `net/ApJoiner.kt`; `rsdk/GpsService.kt`, `GpsSyncState.kt`, `HighlightDispatch.kt`, `RecordingGroup.kt`, `RsdkController.kt`; `ui/MainActivity.kt` (failure listener, 2 `GpsService.start` call sites); strings in 6 locales | `split-main-activity` (hard, tasks 4.6 and 5.2 only) | Only the UI half edits `MainActivity.kt`. After split: `GpsSyncCoordinator.kt` (listener, `startGpsMode`), `RemoteDashboardCoordinator.kt` (`onCameraTapped` call site). Moves ahead of the other `RemoteDashboardCoordinator.kt` / `GpsService.kt` / `OsmoScanner.kt` editors (it is the smallest post-split slice: 2 tasks), see ordered edges in §1.1. |
| `explain-capability-limits` (18) | `ble/CameraModel.kt`, new `ble/CapabilityHints.kt`; `ui/CameraListAdapter.kt` (`onCreateViewHolder`); `ui/MediaPreviewActivity.kt` (`updateTrimUi`); `res/layout/dialog_rtmp.xml`, `res/layout/activity_preview.xml`; new `res/values*/capability_hints.xml`; `chooseGpsCadence` | `split-main-activity` (hard, task 4.1 only) | `chooseGpsCadence`/`gpsCadenceLabel` move to `ui/main/SettingsDialogs.kt`. Everything else is outside `MainActivity.kt`. |
| `clarify-download-failures` (12) | new `net/DownloadFailure.kt`; `net/HttpClient.kt` (additive `downloadDetailed`), `net/MediaDownloader.kt` (`Result` sealed, `Progress.onFileDone` +`failure`); `ui/MainActivity.kt` `onDownloadClicked` listener; `res/layout/activity_main.xml` (`fileText` maxLines); strings in 6 locales | `split-main-activity` (hard, tasks 3.x-4.2) | The `Progress` signature change breaks its only implementer, so net edit and UI edit land together; after split that is `DownloadCoordinator.kt`. Tasks 1.x-2.x are pure `net/` and can start earlier. |
| `improve-action6-import-feedback` (12) | `net/Action6ImportCore.kt`, `net/Action6PhotoImporter.kt` (return type and ctor change), new `ui/Action6ImportSummary.kt`; `MainActivity.autoImportAction6Photos`; strings in 6 locales; `Action6ImportCoreTest` | `split-main-activity` (hard, tasks 2.x-3.2) | The importer's result type changes (`saved/skipped/failed` -> `Action6ImportResult`), so its only caller changes in the same commit; after split that is `Action6AutoImportCoordinator.kt`. Tasks 1.x (pure types in `Action6ImportCore.kt`) can start earlier. |
| `improve-camera-scan-feedback` (16) | `ble/OsmoScanner.kt` (companion, `Listener.onFailed`, counters), new `core/ScanDiagnosis.kt`, `ui/RemoteDashboardView.kt` (new card, `renderScanStatus`), `MainActivity` scan/list/dashboard/`onResume`/`onDestroy`; `res/values/strings.xml` new block, `no_cameras_hint` removed everywhere; 6 locales | `split-main-activity` (hard, tasks 3.x); `explain-remote-unavailable-controls` (ordered: `RemoteDashboardView.kt`, `RemoteDashboardCoordinator.kt`, `MainActivity.kt`); `surface-swallowed-errors` (ordered: `OsmoScanner.kt`); `translate-dashboard-strings` (ordered: `strings.xml`, ru `additional_ui.xml`) | Edits scan, list and dashboard code that the split relocates. `OsmoScanner.Listener.onFailed(Int)` is abstract, so the implementer (`ScanCoordinator` after split) changes in the same task. Tasks 1.x, 2.1, 2.3, 4.1 are additive. |
| `explain-remote-unavailable-controls` (14) | `ui/RemoteDashboardControls.kt`, `ui/RemoteDashboardView.kt` (whole availability layer), `rsdk/ShootingMode.kt`, `rsdk/GpsService.kt` (`RemoteBinder.modeChoices`, new `modeAvailability`); `MainActivity.renderDashboard` tail + RTMP transitions; new `res/values*/remote_unavailable.xml` | `split-main-activity` (hard, tasks 2.5-2.6); `surface-swallowed-errors` (ordered: `rsdk/GpsService.kt`, `RemoteDashboardCoordinator.kt`) | `render(...)`/`renderModeSetting`/`renderGpsSetting` call sites move to `RemoteDashboardCoordinator.kt`; RTMP re-render wiring needs `RtmpCoordinator`. Tasks 1.x and 3.1 do not touch `MainActivity` and can start earlier. |
| `explain-out-of-range-saved-cameras` (11) | new `core/SavedCameraAvailability.kt`; `ui/CameraListAdapter.kt` (`CamRow`, `onBindViewHolder`), `res/layout/item_camera.xml`, `ui/RemoteDashboardView.kt` (`Camera`, tray sublabel); `MainActivity` scan phase, `rebuildCameraList`, `onCamRowClick`, `startGpsMode`, `renderDashboard`; new `res/values*/saved_camera_range.xml`; `camera_not_in_range` reworded in 6 files | `split-main-activity`, `improve-camera-scan-feedback` (hard); `explain-remote-unavailable-controls`, `surface-swallowed-errors`, `explain-capability-limits`, `translate-dashboard-strings` (ordered, see §1.1) | `scanPhase` must be derived from scan-feedback's scan state (`finishScan`), not added as a second variable (design, Dependencies). The tray card listeners it must not collide with are rewritten by remote-unavailable (design: "apply after"). `startGpsMode` is also edited by surface-swallowed (start call) and out-of-range (final toast): same function. Tasks 1.1, 2.x need none of them. |
| `refresh-action6-import-doc` (8) | `ACTION6-AUTO-IMPORT.md`, `README.md` | `improve-action6-import-feedback` (hard on content) | Its failure-reporting section must describe the shipped reasons and dialog (design D4, task 1.1). Writing it earlier means writing it twice. No code file shared. |

### 1.1 Shared files and the order picked

Order of the four heavy editors of the dashboard: **swallowed -> remote-unavailable -> scan-feedback -> out-of-range**. Why this order: swallowed is the smallest post-split slice (2 tasks) and its other work is pure; remote-unavailable rewrites `RemoteDashboardView`/`render` wholesale, so the additive scan card rebases onto it rather than the reverse; out-of-range is last because it consumes scan-feedback's scan state (hard) and names remote-unavailable's card listeners as "apply after".

| Shared file (after split) | Editors | Order | Why |
|---|---|---|---|
| `ui/main/RemoteDashboardCoordinator.kt` | swallowed (`onCameraTapped` start call), remote-unavailable (`render` tail), scan-feedback (`render` scanning arg), out-of-range (`render` `Camera` mapping) | swallowed -> remote -> scan -> saved | Last three edit the same call expression in `render`; swallowed's edit is one function away but is sequenced first to make the four-way order total. |
| `ui/RemoteDashboardView.kt` | remote-unavailable (availability layer, listeners ~291-292), scan-feedback (new card, `renderScanStatus`), out-of-range (`Camera`, sublabel ~280-289) | remote -> scan -> saved | Rewrite first; additive edits rebase. Out-of-range states it explicitly. |
| `rsdk/GpsService.kt` | swallowed (`request*`, `startLocation`, `linkLost`, `stop`, companion), remote-unavailable (`RemoteBinder.modeChoices`, `modeAvailability`) | swallowed -> remote | Different functions; swallowed touches far more lines, so the small edit rebases. |
| `ble/OsmoScanner.kt` | swallowed (`stop()` catch), scan-feedback (companion, `Listener`, `start`, `onScanFailed`, stop log line) | swallowed -> scan | Both edit `stop()`'s neighbourhood (stop log line vs catch log). |
| `ui/main/GpsSyncCoordinator.kt` | swallowed (listener, `startGpsMode` start call), out-of-range (`startGpsMode` final toast) | swallowed -> saved | Same function. |
| `ui/main/ScanCoordinator.kt`, `CameraListCoordinator.kt` | scan-feedback, out-of-range | scan -> saved | Same as the hard edge. |
| `ui/main/MainActivity.kt` (after split) | remote-unavailable (`rtmp.events.stateChanged` wiring), scan-feedback (`onResume`/`onDestroy` calls) | remote -> scan | Adjacent lines in `onCreate`/lifecycle. |
| `ui/CameraListAdapter.kt` | capability (`onCreateViewHolder`), out-of-range (`CamRow`, `onBindViewHolder`) | capability -> saved | `item_camera.xml` is edited only by out-of-range. |
| `res/values/strings.xml`, locale `strings.xml`, `values-ru/additional_ui.xml` | translate (dashboard block, `xmlns:tools`, `month_abbreviations`), scan-feedback (deletes `no_cameras_hint`), out-of-range (`camera_not_in_range` line; ru in `remote_ui.xml`) | translate -> scan, translate -> saved | Translate is Wave 1, so this costs nothing. All *new* strings go to per-change files (see above), so no other string overlap remains. |

Single-editor files (no edge): `net/HttpClient.kt`, `net/MediaDownloader.kt`, `res/layout/activity_main.xml` (clarify only; action6 deliberately avoids `HttpClient` and builds its own `SinkCapture`); `ui/MediaPreviewActivity.kt`, `activity_preview.xml`, `dialog_rtmp.xml` (capability only; `MediaPreviewActivity` calls only the static `MediaDownloader.downloadedUri/mimeOf`, which clarify must keep); `ui/main/SettingsDialogs.kt` (capability only; remote-unavailable's `chooseShootingMode` is compile-check only).

`translate-dashboard-strings` has **no** ordering edge to capability, remote-unavailable or the string-adding clarify/action6/swallowed changes (their strings are in dedicated files). It is still the first merge so its lint rule and test cover them; that is advice, not a dependency.

## 2. Waves

A wave starts when every change it depends on has **merged** (not just been built). Create the wave's worktrees from the commit that contains the previous wave.

**Wave 1: ready now (3 parallel worktrees, no mutual files)**
1. `split-main-activity`: the long pole.
2. `split-camera-session`: independent of everything; can finish whenever.
3. `translate-dashboard-strings`: small; merge first so later branches build against the new lint rule.

**Wave 1b (optional): early start while `split-main-activity` is in flight.** These task subsets compile alone and do not touch `MainActivity.kt` or any symbol the split moves. A worktree can start them now and stop at the gate; the rest of the change is Wave 2.

| Change | Can start now | Held until split |
|---|---|---|
| surface-swallowed | 1.1-1.2, 2.1-2.5, 3.1, 4.1-4.5, 4b.1, 5.1 | 4.6, 5.2 |
| explain-capability-limits | 1.x, 2.x, 3.1, 5.x, 6.1, 7.x | 4.1 |
| clarify-download-failures | 1.x, 2.x | 3.x, 4.x |
| improve-action6-import-feedback | 1.1-1.4 | 2.x, 3.x |
| improve-camera-scan-feedback | 1.x, 2.1, 2.3, 4.1 | 2.2, 3.x, 4.2, 5.x |
| explain-remote-unavailable-controls | 1.1-1.5, 3.1 | 2.x |
| explain-out-of-range-saved-cameras | 1.1, 2.1, 2.2 | 3.x-5.x (also needs scan-feedback, remote-unavailable) |

**Wave 2: after `split-main-activity` has merged (4 parallel worktrees, no mutual files)**
`surface-swallowed-errors`, `explain-capability-limits`, `clarify-download-failures`, `improve-action6-import-feedback`.

**Wave 3: after `surface-swallowed-errors` (remote) / `improve-action6-import-feedback` (doc) have merged**
- `explain-remote-unavailable-controls` (needs swallowed: `GpsService.kt`, `RemoteDashboardCoordinator.kt`).
- `refresh-action6-import-doc` (needs action6 only; tiny).

**Wave 4: after `explain-remote-unavailable-controls` and `translate-dashboard-strings` have merged**
- `improve-camera-scan-feedback` (also already after swallowed).

**Wave 5: after `improve-camera-scan-feedback` and `explain-capability-limits` have merged**
- `explain-out-of-range-saved-cameras`.

Waves 3-5 are the conservative reading: the ordered edges are same-file, disjoint-region edges, so the implementer of a later wave can still start in Wave 2 (its early-start tasks are in Wave 1b) and only wait to *merge*. What cannot be shortened is the hard part: scan-feedback's scan state must exist before out-of-range is finished.

**Critical path (strict):** `split-main-activity` (42) -> `surface-swallowed-errors` (25) -> `explain-remote-unavailable-controls` (14) -> `improve-camera-scan-feedback` (16) -> `explain-out-of-range-saved-cameras` (11) = 108 tasks end to end. Of those, only the slices held until their predecessor are really on the path after Wave 1b early start: swallowed 4.6 + 5.2 (2), remote-unavailable 2.1-2.6 (6), scan-feedback 2.2, 3.x, 4.2, 5.x (about 12), out-of-range 3.x-5.x (about 8). Without ordered edges the path would be `split-main-activity` -> scan-feedback -> out-of-range (69). Other chains: `split-main-activity` -> `improve-action6-import-feedback` (12) -> `refresh-action6-import-doc` (8) = 62. `split-camera-session` and `translate-dashboard-strings` are off the path.

### Shortening the path: pipelining on split gate tasks

`split-main-activity` commits one task at a time and each commit leaves the tree building (its Migration Plan). A follower can start its `MainActivity` tasks once the named split tasks are merged, before the split is done.

| Follower | Split tasks that must be merged first |
|---|---|
| explain-capability-limits | 2.3 (`SettingsDialogs`) |
| clarify-download-failures | 5.4 (`DownloadCoordinator`, `TransferGate`) |
| improve-action6-import-feedback | 5.4, 5.5 (`Action6AutoImportCoordinator`) |
| surface-swallowed-errors | 4.3 (`GpsSyncCoordinator`), 7.2 (`RemoteDashboardCoordinator`) |
| improve-camera-scan-feedback | 3.1, 3.2, 7.2 |
| explain-remote-unavailable-controls | 4.1, 4.2, 7.2 |
| explain-out-of-range-saved-cameras | 3.1, 3.2, 4.3, 7.2 |

Group 7 is the late gate for four followers, but `RemoteDashboardCoordinator` depends only on scan (3.1), list (3.2), GPS (4.3), `SettingsDialogs` (2.3), wake (2.5) and `DashboardCameraMenu` (7.1), per the split's own call graph (Decision 4), not on gallery, download or connection (groups 5-6). If `split-main-activity` runs groups 7.1-7.2 right after 4.3, scan-feedback, remote-unavailable, swallowed and out-of-range can start roughly 15 tasks earlier; only clarify and action6 then wait for group 5. This needs the split's task order edited (artifact change, not done here; see open question 9).

## 3. Settled seams: where each later change edits after the split

The split's own "Seams for the later polish changes" table is partly stale (it lists files these changes do not edit and misses files they do; see open question 8). This table supersedes it for dispatch.

| Change | Symbol today in `MainActivity.kt` | Edit in (after split) | Note |
|---|---|---|---|
| scan-feedback | `startCameraScan`, scan end `postDelayed`, `onHit`, `scanner`, `discovered`, `promptEnableBluetooth`, `enableBtLauncher` | `ui/main/ScanCoordinator.kt` | New `finishScan` and `scanEnd` Runnable live here; scan status is computed here and pushed out through a new `ScanCoordinator.Events.onScanStatus` wired in `onCreate` to `RemoteDashboardCoordinator`. `finishScan`'s `connecting` guard reads `OffloadState.connecting`: pass a `() -> Boolean` from `ConnectionCoordinator`. `autoPick` block stays here. |
| scan-feedback | `SCAN_WINDOW_MS` | `ble/OsmoScanner.kt` companion | Split task 3.1 creates `ScanCoordinator.SCAN_WINDOW_MS = 4000L`. Scan-feedback must delete that and use `OsmoScanner.SCAN_WINDOW_MS`, so the constant keeps one owner (split task 8.2 greps for exactly one). |
| scan-feedback | `onRequestPermissionsResult` denial branch | `ScanCoordinator.kt` (REQ_PERMS branch) | `MainActivity.onRequestPermissionsResult` keeps only forwarding. |
| scan-feedback | `onResume` (consume `settingsScan`), `onDestroy` (remove `scanEnd`) | `ui/MainActivity.kt` | One-line calls `scan.onResume()` / `scan.onDestroy()`; the destroy call goes where `scanner?.stop()` was (split Decision 7 fixes the order). `settingsScan` is a `ScanCoordinator` field, separate from `pendingScan` (which `BusySnapshot` reads). |
| scan-feedback | `selectorHint` writes, `renderHint` | delete `ScanCoordinator.renderHint` | `selectorHint` view stays bound in `MainViews` (dead UI, scan-feedback Decision 8). |
| scan-feedback | `renderDashboard` (`scanner?.isScanning()` arg) | `RemoteDashboardCoordinator.render` | Reads `ScanResults.isScanning`. |
| out-of-range | `scanPhase` (new) | `ScanCoordinator.kt`, exposed as `ScanResults.phase` | Derived from scan-feedback's scan state; COMPLETED only when the scan ended without a failure code (open question 5). Readers: `CameraListCoordinator.rebuild`, `RemoteDashboardCoordinator.render`, `GpsSyncCoordinator.startGpsMode`. |
| out-of-range | `rebuildCameraList` | `CameraListCoordinator.rebuild` | `CamRow.availability` is set here; `CamRow` itself stays in `ui/CameraListAdapter.kt` (the split does not touch the adapter). |
| out-of-range | `onCamRowClick` | `CameraListCoordinator` row tap + `RowGuards.notInRange` | Lockout order stays `sessionBlocked()` first; `tapOutcome` only replaces the `device == null` branch. |
| out-of-range | `startGpsMode` final toast | `GpsSyncCoordinator.kt` | Reads `CameraRoster.rows` for the row's availability. Also edited by swallowed (start call): merge swallowed first. |
| out-of-range | `renderDashboard` `Camera` mapping | `RemoteDashboardCoordinator.render` | |
| remote-unavailable | `renderDashboard` tail (`renderModeSetting`, `renderGpsSetting`, `render(...)`) | `RemoteDashboardCoordinator.render` | |
| remote-unavailable | `rtmpBusy \|\| rtmpStreaming`, RTMP transitions | `RtmpCoordinator` exposes a read-only `holdsLink`; re-render wired in `MainActivity.onCreate` as `rtmp.events.stateChanged = { banner.render(); dashboard.render() }` | Do not call the dashboard from `SessionLockBanner.render()` (the design's "end of `renderLock()`"): after the split the banner must not depend on the dashboard. |
| remote-unavailable | `chooseShootingMode`, `requestMode` | `SettingsDialogs.kt` | Compile check only. |
| surface-swallowed | `gpsStateListener` add/remove next to `GpsSyncState` | `GpsSyncCoordinator.attach()/detach()` | New `failureListener` goes here; toast through `MainHost.toast`, guarded by `MainHost.isUiAlive`. |
| surface-swallowed | `GpsService.start` at :511-513 (locked-session branch of `view.onCamera`) | `RemoteDashboardCoordinator.onCameraTapped` | Uses `SettingsDialogs.selectedGpsCadence()`. |
| surface-swallowed | `GpsService.start` at :1301 | `GpsSyncCoordinator.startGpsMode` | Also check `launchReconnect`. |
| surface-swallowed | `BindFailure.describe` use (:2095-2105) | `WifiDatalinkFlow.kt` | Compile check only. |
| capability | `chooseGpsCadence`, `gpsCadenceLabel` | `SettingsDialogs.kt` | Footer view after `show()`. |
| capability | `promptRtmp` | `RtmpForm.kt` | No Kotlin edit; layout only. |
| clarify | `onDownloadClicked` `Progress` listener, `overallText`, `fileText`, `progressArea` | `DownloadCoordinator.kt` | `MediaDownloader` is constructed there. |
| action6 | `autoImportAction6Photos` | `Action6AutoImportCoordinator.run` | Its inputs map to `datalinkGen` -> `WifiDatalinkFlow`, `downloadRunning` -> `TransferGate`, `toast` -> `MainHost.toast`, `logLine` -> `MainLog.logLine`. The summary dialog takes `host.activity`. |

`split-main-activity` Dependencies requires the `Action6PhotoImporter` and `MediaDownloader.Progress` shapes to stay source-compatible. Both are deliberately changed by action6 and clarify; that is fine only because they land after the split and update the named coordinator in the same commit.

## 4. Graph

```mermaid
graph TD
    SCS[split-camera-session]
    SMA[split-main-activity]
    TDS[translate-dashboard-strings]
    SSE[surface-swallowed-errors]
    ECL[explain-capability-limits]
    CDF[clarify-download-failures]
    IAF[improve-action6-import-feedback]
    RAD[refresh-action6-import-doc]
    ICS[improve-camera-scan-feedback]
    ERU[explain-remote-unavailable-controls]
    EOR[explain-out-of-range-saved-cameras]

    SMA --> SSE
    SMA --> ECL
    SMA --> CDF
    SMA --> IAF
    IAF --> RAD
    ICS --> EOR

    SSE -. same files .-> ERU
    ERU -. same files .-> ICS
    ICS -. same files .-> EOR
    ECL -. same file .-> EOR
    TDS -. same files .-> ICS
```

Solid: hard dependency (a change needs the other's output). Dotted: ordered same-file edge. The graph shows the transitive reduction: `SMA` also gates `ERU`, `ICS` and `EOR` through `SSE`, and `SSE -> ICS`, `SSE -> EOR`, `ERU -> EOR`, `TDS -> EOR` are implied by the chain. `SCS` has no edges. There is no `TDS` edge to ECL, ERU, CDF, IAF or SSE (dedicated string files).

## 5. Contradictions and open questions

1. **The camera selector list is never shown, and that strands real work.** Verified in source: `selectorGroup.visibility = GONE` at `MainActivity.kt:523`, `:1556`, `:1568` and nothing sets it `VISIBLE`. The Stream tile exists only on that list, and `promptRtmp`/`startRtmp` are reachable only through `onCamRowLivestream` (`:750`, `:1200`). So on this branch RTMP livestream cannot be started from the UI, and the lock banner is hidden with the group. Consequences across changes:
   - `explain-capability-limits`: RTMP note (3.1), tile tooltips (5.1), card long-press (5.2) land on unreachable views.
   - `explain-out-of-range-saved-cameras`: all of group 5 (row state line, icon, `swipeTiles`, row-tap outcome) plus the `swipeTiles`/`statusIcon`/`tapOutcome` parts of 1.1. Its own Open Questions asks exactly this.
   - `explain-remote-unavailable-controls`: `LIVESTREAM_HOLDS_LINK` and the RTMP re-render (2.6) can never trigger; its message tells the user to "stop it from the banner", which is hidden.
   - `split-main-activity`: `RtmpCoordinator`, `RtmpForm`, `RowGuards`, the row actions in `CameraListCoordinator` are carried over as live code.
   - `improve-camera-scan-feedback` is unaffected (its card is on the dashboard) but keeps the dead `selectorHint`/`btnRescan`.
   Needs a decision before Wave 2 is dispatched. Recommended default: keep the list as is, implement the changes as written (small), and handle removal as a separate later change that also deletes the tasks above and the split units. Deleting it earlier would invalidate `split-main-activity`'s task list.
2. **The reworded `camera_not_in_range` points at a control the user cannot see.** Out-of-range D7 says "…then tap Rescan". `Rescan` is the hidden `btnRescan` label (`strings.xml:18`); the dashboard shows "Find my cameras" (`dashboard_scan`, `strings.xml:238`) and, after scan-feedback, "Scan again" (`scan_again`). The message should name a visible control; ties to question 1.
3. **`SCAN_WINDOW_MS` is placed twice.** Split task 3.1 puts it in `ScanCoordinator`; scan-feedback 2.1 puts it in `OsmoScanner`'s companion. Resolved above: scan-feedback moves it to `OsmoScanner` and deletes the coordinator copy.
4. **`startScan` throwing is claimed by nobody.** `surface-swallowed-errors` row 9 (`OsmoScanner.kt:54`, `startScan` may throw, uncaught) is marked "Owned by `improve-camera-scan-feedback`", but scan-feedback only handles "no scanner" and `onScanFailed` (task 2.2) and leaves `startScan(null, settings, cb)` untouched (2.1). Assign it: either add a `try/catch` that calls `onFailed` to scan-feedback task 2.2 or take it back into swallowed 2.4.
5. **`scanPhase` COMPLETED after a failed scan.** Out-of-range D2 sets COMPLETED when the 4 s runnable fires; scan-feedback replaces that runnable with `finishScan(s, failureCode)`. A throttled or failed scan with no hits would mark every saved camera "not found nearby", although nothing was searched. Out-of-range's own risk list accepts this for the old code; with scan-feedback underneath it should set COMPLETED only when `failureCode == null`.
6. **Remote-unavailable vs out-of-range ordering is worded two ways.** Remote-unavailable: other `RemoteDashboardView` editors "should land before or be rebased on this change". Out-of-range: "apply it after that change". Treated as: remote-unavailable merges first, out-of-range rebases.
7. **`split-camera-session` task 4.2 audit is order-sensitive.** `git diff --stat e32f0a2` is expected to show no `ui/MainActivity.kt`, `res/` or golden-resource changes. Once any other change has merged that is false. Use the commit before its task 1.1 as base (as `split-main-activity` 8.2 already does).
8. **The split's seams table disagrees with the later changes.** It names `RemoteDashboardCoordinator`/`CameraListCoordinator`/`RowGuards` for capability hints (the change edits `SettingsDialogs`, `CameraListAdapter`, layouts), `GpsSyncCoordinator` for remote-unavailable (it edits `RemoteDashboardCoordinator.render` and RTMP wiring), and omits `ScanCoordinator` for out-of-range, `RemoteDashboardCoordinator` for scan-feedback and surface-swallowed, `MainActivity.onResume/onDestroy` for scan-feedback. Section 3 is the corrected map; the split artifact should be updated or the implementer told to use this file.
9. **Split task order delays four followers.** See "Shortening the path". Moving 7.1-7.2 ahead of groups 5-6 is safe by the split's own call graph but changes `tasks.md`; the main agent decides.
10. **`translate-dashboard-strings` expectations depend on landing order.** Task 1.1 expects the new test to fail on exactly 11 dashboard keys, `month_abbreviations` (ru) and 11 suppressions; that holds only on a base without half-translated strings from other changes. Its lint rule then fails any branch that has not rebased and adds an untranslated key. Land it first and branch Wave 2 from it.
11. **Two classifiers for the same failures.** `net/DownloadFailure.kt` (`classifyDownloadFailure`, `HttpClient.FetchResult.sinkFailed`/`SinkWriteException`) and `net/Action6ImportCore.kt` (`classifyAction6Error`, `SinkCapture`) each detect ENOSPC and sink-write failures independently, and each adds user strings for "storage full" and "connection lost". Not a blocker (action6 explicitly avoids `HttpClient`). Review the two sets of wording together, and consider letting action6 use `downloadDetailed().sinkFailed` if clarify merges first.
12. **`refresh-action6-import-doc` verifies against symbols that move.** Task 1.1 compares the guide with `MainActivity.autoImportAction6Photos`; after the split that is `Action6AutoImportCoordinator.run`. Wording only.
13. **Failure toasts and "trying anyway" stack.** After out-of-range, a NOT_FOUND tray tap shows `saved_camera_trying_anyway`; if the link then times out, swallowed shows `gps_failed_connect`. Intended and complementary, but nobody lists it in a manual check; add one when both have landed.
14. **Spec deltas do not collide at archive time.** All 11 changes only ADD requirements, each to its own capability (`media-download`, `capability-hints`, `saved-cameras`, `camera-remote`, `action6-photo-import`, `camera-discovery`, `action6-import-docs`, `camera-session-structure`, `main-screen-structure`, `failure-reporting`, `localization`), so archive order is free.

15. **Per-change string files are an override, not what the artifacts say.** `surface-swallowed-errors` 5.1, `improve-camera-scan-feedback` 5.1-5.2, `clarify-download-failures` 4.1 and `improve-action6-import-feedback` 3.3 name `strings.xml` (and ru `remote_ui.xml` / `additional_ui.xml`). §1 tells implementers to use per-change files instead; sync those task texts when convenient. `translate-dashboard-strings`'s test reads all `values*/*.xml`, so the move does not affect it.
