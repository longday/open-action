# Design

## Context

Line numbers below are at base commit `e32f0a2` of `app/src/main/java/dev/konraditurbe/osmosis/ui/MainActivity.kt` (3035 lines). They include each member's leading comment. Implementers locate code by symbol; other changes may shift numbers. Motivation is in `proposal.md`.

What the file is today:

- One class `MainActivity` implements `OsmoScanner.Listener` and `GattClient.Listener` (`MainActivity.kt:86`), so BLE scan hits (`onHit` 2759-2784) and every GATT frame (`onReady` 2786, `onNotification` 2820-2928, `onDisconnected` 2930) land in the Activity. GATT callbacks arrive off the main thread; the code already hops with `main.post` where it touches views (`onPaired` 1775-1824, hop at 1788; `onDisconnected` 2930-2956).
- About 60 mutable fields (88-302, plus the groups at 357-395, 481-482, 526-527, 1027, 1099-1103, 1335-1447, 1501, 1750, 2188-2283) are read across concerns. The three "is the app idle" checks each hand-list a different subset of them: `updateAppearanceIfIdle` (313-327), `renderFirstRunGuide` (457-465), `wakeAvailable` (534-537).
- `teardownOffload` (1308-1333) resets a specific field list and deliberately not others (SSID, password, model identity, `wpa3FallbackDone`, `cameraBindFailure`, `cameraUnreachable`).
- Four `registerForActivityResult` launchers are created as field initializers in this order: `previewLauncher` (168), `enableBtLauncher` (193), `wifiPanelLauncher` (199), `wakePermission` (527). Android derives the result keys from registration order.
- `onNewIntent` (870-887) calls `setIntent`, then reads shortcut MAC and arms `autoPickMac` (885); the predicates at 318-319, 459-460 and 925-926 read the live `intent`.
- Permission results are routed by request code in one `onRequestPermissionsResult` (1687-1709) with codes at 3007-3008.
- Only `CameraShortcuts.kt:37` and the manifest (`.ui.MainActivity`, `configChanges` for rotation, `singleTop`) refer to the class from outside. No test touches it.

Scope boundary: behavior-preserving. Not touched: `CameraSession.kt`, `MediaDownloader.kt`, `Action6PhotoImporter.kt`, `CameraListAdapter.kt`, `RemoteDashboardView.kt`, resources, manifest.

## Goals / Non-Goals

**Goals**
- Each later polish change edits one or two small files under `ui/main/` and never `MainActivity.kt`.
- Every shared field has exactly one owner.
- Each task group compiles, passes `:app:testDebugUnitTest` and `:app:lintDebug`, and can be reverted alone.
- Decision logic that was untestable inside the Activity (launch extras, idle gating, teardown reset) becomes JVM-testable.

**Non-Goals**
- No ViewModel, DI container, coroutines, Flow, Compose or navigation component; no lifecycle-observer rewrite.
- No threading changes and no "fixing" of today's unsynchronized fields that BLE callbacks mutate (`activateState`, `credsRequested`, `lastPairStatus`, `reqSeen`, `connecting`). They stay plain and on the same threads.
- No de-duplication beyond the one in Decision 6, and no renaming of strings, prefs, log lines or toasts.
- No test for wiring, for dialogs, or for anything needing a device.

## Decisions

### 1. Package, naming, visibility

New package `dev.konraditurbe.osmosis.ui.main` in `app/src/main/java/dev/konraditurbe/osmosis/ui/main/`. `MainActivity` stays at `ui.MainActivity` (manifest, `CameraShortcuts` unchanged). New types are `internal` (the module already uses `internal` for `RemoteDashboardView`, `PhoneLeanDialog`). Units are named `*Coordinator` when they own state and drive other units, `*Controller` when they own one widget or dialog, and `*Flow` for the two halves of the connection sequence.

Why a subpackage rather than flat `ui/`: `ui/` already holds 16 files, and `CameraListAdapter`, `RemoteDashboardView` and other widgets would be buried among 30 more. Alternative considered: Kotlin extension functions on `MainActivity` in sibling files. Rejected: it moves lines but not state, so the fields would still be shared and the collisions remain.

### 2. Composition root and one small host interface

`MainActivity` constructs every unit in `onCreate` (and the four launcher-owning units as property initializers, see Decision 7), and wires the callbacks between them. It implements two small interfaces that replace today's implicit "everything is `this`":

```kotlin
internal interface MainHost {
    val activity: AppCompatActivity      // context, resources, dialogs, services
    val main: Handler                    // the existing Handler(Looper.getMainLooper())
    val isForeground: Boolean            // foregroundResumed (302)
    val isUiAlive: Boolean               // !isFinishing && !isDestroyed (checked at 596, 1733, 1873, 2053, 2094)
    fun toast(s: String)                 // body of toast() 2609: main.post { Toast SHORT }
}
internal interface MainNavigation {      // switchToGrid 1554 / switchToSelector 1561
    val galleryVisible: Boolean          // gridGroup.visibility == VISIBLE
    fun showGallery()
    fun showSelector()                   // calls connection.teardown() first, then dashboard.render()
}
```

`MainViews` (new, `MainViews.kt`) holds the `findViewById` lookups now at 88-108, 727-737, 2210-2217 and the two FABs and `loadMoreSpinner`, bound once in `onCreate`. Units receive only the views they use.

Everything else a unit needs from a sibling is a read-only interface or a callback declared next to the unit that calls out (Decision 4). No unit holds a reference to `MainActivity` as a concrete type.

### 3. Units, what moves, where from

All files are in `ui/main/`. Ranges are base-commit lines to cut from `MainActivity.kt`.

| File | Owns / contains | Moves from |
|---|---|---|
| `MainLog.kt` | top-level `logLine(s)`, `ByteArray.toHex`, `String.truncatePayload`, `fmtBytes(Context, Long)` | 2960-2963, 3025-3035, 2750-2757, `onLog` 2958 |
| `LaunchHooks.kt` | pure parse of launch extras (Decision 5a) | 806-848 reads, 859-863, repeated shortcut-or-`listOf("wifi","autoscan","offload")` terms at 318-319, 459-460, 925-926 |
| `BusySnapshot.kt` | pure idle predicates (Decision 5b) | 313-327 (predicate part), 457-465 (predicate part), 534-537 (predicate part) |
| `OffloadState.kt` | pure session flags + `resetForTeardown()` (Decision 5c) | 126, 133-142 (less `downloadRunning`), 232-240, 246-249, 260-262, 266, 270, 1308-1333 (reset part) |
| `AppearanceController.kt` | `appearance`, `appearanceDark`, `appearanceReopening`; `updateMainSystemBars`, `updateIfIdle`, `showOptions`; initial `AppearanceSettings.read` in `onCreate` | 299-301, 304-311, 313-339, 694-702 |
| `SettingsDialogs.kt` | GPS cadence store + dialog, shooting-mode dialog, dashboard options, quick guide and first-run guide state, battery-history sources, phone-lean dialog and its resume/pause/dismiss | 350-382 (less 357-358), 399-429, 431-482, 892-893, 897-898, 904 |
| `LogExportController.kt` | Save-logs checkbox wiring, `startFileLogging`, `stopFileLogging`, share-after-stop dialog, gzip share | 768-786, 2965-3002 |
| `CameraWakeController.kt` | `wakeAdvertiser`, `wakePermission` launcher, `wakeAvailable`, `tryWakeCamera`, `cancel()` in pause | 526-557, 899 |
| `ScanCoordinator.kt` | `btAdapter`, `scanner`, `discovered`, `autoPick`, `autoPickMac`, `pendingScan`, `enableBtLauncher`; `start`, `promptEnableBluetooth`, `requiredPerms`, REQ_PERMS result branch, `onHit`, `renderHint`, `SCAN_WINDOW_MS`, `ScannedCamera` (was private `Cam`), `armShortcut(mac)` (was the `autoPickMac = mac` write at 885); implements `OsmoScanner.Listener` | 122-123, 191-198, 1098-1156, 1680-1685, 1700-1708, 2759-2784, hint text 1122 and 1175-1179, `scanner?.stop()` 917, `btAdapter` init 801 |
| `CameraListCoordinator.kt` | `camRows`, `savedCameras`, `cameraAdapter`; `rebuild()`, row tap, delete confirm, `forgetCamera`, `CamRow.remoteTarget()`; implements `CameraListAdapter.Actions` | 100-101, 106, 118, 397, 747-766, 1158-1197, 1241-1268 |
| `RowGuards.kt` | the two guard prologues shared by row actions (Decision 6) | 1183-1196, 1200-1214, 1218-1232 (guard parts) |
| `RtmpForm.kt` | the RTMP dialog and the prefs it reads/writes, `currentSsid`, `rtmpQualities`, defaults | 1338-1436, 3015-3016 |
| `RtmpCoordinator.kt` | `rtmp`, `rtmpBusy`, `rtmpStreaming`, `rtmpBattery`, `rtmpHost`, `rtmpStep`, `rtmpRow`, `rtmpSession`, `rtmpPref`, `startRtmp`, listener per session, `stop()`, row livestream guard | 1199-1215, 1335-1336, 1438-1552, `rtmp?.stop()` 916 and 1304 |
| `SessionLockBanner.kt` | `lockBanner`, `render()` (was `renderLock`), banner tap, row/rescan locking | 108, 788-799, 991-1025 |
| `GpsSyncCoordinator.kt` | `pendingGpsTarget`, `gpsCadenceAtPermissionRequest`, `launchReconnect`, `startGpsMode`, row GPS action, GPS permission result, launch-reconnect on post-resume, saved-state keys, `gpsStateListener` add/remove | 109-117, 357-358, 698-701, 922-945, 947-960 (listener part), 1217-1239, 1270-1306, 1693-1699 |
| `CameraRemoteDialog.kt` | `cameraRemoteDialog`, `show()`, `dismiss()` | 1027-1082, 906 |
| `MediaStorageResolver.kt` | `storageForBit`, `applyStorageAndSort`, `resolveStorage`, `probeStorage`, `reset()` | 2283-2335, `storageForBit.clear()` at 2029 |
| `GalleryCoordinator.kt` | `grid`, `gridCols`, `gridSpacer`, `adapter`, `imageLoader`, `metaLoader`, chips, `previewLauncher`; `show` (was `showGrid`), column math, spacing, chip wiring and reset, `applyChips`, `updateBulkDeleteFab`, `openPreview`, `launchPreview`, `removeFromGrid`, `clear()`, `onOrientationChanged()` | 88-94, 164-166, 168-189, 962-981 (column part), 2112-2277 (less download FAB), 2434-2455, 2589-2607 |
| `GalleryPagination.kt` | `loadingMore`, `installPullToLoadMore`, `loadMorePages` | 2279-2282, 2337-2403 |
| `GalleryActions.kt` | `cmdExec`, long-press menu, favorite toggle, single and bulk delete, `BULK_DELETE_NAMES_SHOWN` | 208-214, 2457-2587, 3013 |
| `DownloadCoordinator.kt` | `TransferGate` (the former `downloadRunning`), progress views, `onDownloadClicked`, `updateFab`, `resumeAfterRejoin`, download result text | 95-99, 128-133, 2229-2244, 2612-2626, 2661-2748 |
| `Action6AutoImportCoordinator.kt` | auto-import checkbox, `run(files, generation)` and its result toast | 740-746, 2628-2659 |
| `OffloadDialogs.kt` | pairing-approval dialog + power blink, not-activated dialog, password prompt, unrecognized-model dialog, Wi-Fi-off dialog | 228-230, 1601-1615 (dialog), 1644-1678, 1725-1773, 1879-1897 |
| `BlePairingFlow.kt` | `GattClient.Listener`; `pairPin`, `bleDroneSerial`, keepalive, activation state, notification flood counters, `onPaired`, `pairIdentity`, `parseStatusPackString`, `onReady`, `onNotification`, `onDisconnected` | 216-219, 224-226, 248-258, 264-296, 1711-1723, 1775-1833, 2786-2956, 3004 |
| `WifiDatalinkFlow.kt` | `wifiPanelLauncher`; `maybeStartOffload`, `promptWifiConsent`, `startWifiFlow`, `startDatalink`, `onWifiJoinFailed`, `reportUnreachable`; `datalinkGen`, `pendingSession`, `apJoiner` | 124-125, 144-161, 199-202, 1835-1877, 1899-2110 |
| `ConnectionCoordinator.kt` | facade: `choose(device)`, `warnUnrecognized` call, `connectAndOffload`, `teardown()`, `setConnectProgress`, `pillName`, `status`, `datalink`, `gattClient`; implements `CameraSessionInfo`; owns `OffloadState` | 119, 204-206, 237-240 (identity), 1308-1333, 1574-1599, 1617-1642, 2405-2432, 903-920 (cleanup) |
| `RemoteDashboardCoordinator.kt` | `dashboard`, `dashboardSelected`, `dashboardBinding`, `dashboardRemote`, service connection; `setup`, `onCameraTapped`, `render`, `releaseBinding` | 298, 383-395, 484-524, 594-597, 598-610 and 669-691 |
| `RemoteDashboardActions.kt` | per-render handler binding (`onDisconnect`, `onShutter`, `onGroup`, `onGesture`, `onQuickSwitch`, `onHighlight`, `onSleep`) | 611-668 |
| `DashboardCameraMenu.kt` | long-press manage menu (move, reconnect toggle, wake, forget) | 559-592 |
| `MainViews.kt`, `MainHost.kt` | Decision 2 | 88-108 and view lookups |

`MainActivity` keeps: constructor-time launchers' owners wiring, `onCreate` (insets 709-715, back callback 717-725, composition), `onNewIntent`, `onResume`, `onPause`, `onDestroy`, `onPostResume`, `onSaveInstanceState`, `onStart`, `onStop`, `onConfigurationChanged`, `applyOrientationChrome` (983-989), `selfTestDuml` (1084-1096), `dashboardBatteryTick` (341-348), `onRequestPermissionsResult`, `switchToGrid`, `switchToSelector`, `MainHost` and `MainNavigation`. Expected size: about 450 lines.

Expected size of the biggest new files: `BlePairingFlow` about 380, `WifiDatalinkFlow` about 330, `GalleryCoordinator` about 300, `RtmpCoordinator` about 140, everything else under 250.

### 4. Seams: who calls whom

The graph has cycles today (scan → list → connect → gallery → selector → scan). They are cut with callbacks declared in the callee-facing unit and wired once in `onCreate`, and with read-only views of state. Direction of dependency, caller → callee:

```
MainActivity (composition, lifecycle, nav)
  ├─ ScanCoordinator ──events──▶ list.rebuild, dashboard.render, connection.choose, gps.onShortcutCameraSeen
  ├─ CameraListCoordinator ──routes──▶ connection.choose, rtmp.onRowLivestream, gps.onRowGps ; reads ScanResults
  ├─ ConnectionCoordinator
  │    ├─ BlePairingFlow ─▶ OffloadDialogs, WifiDatalinkFlow.start (via maybeStartOffload)
  │    └─ WifiDatalinkFlow ─events─▶ gallery.show, autoImport.run, download.resumeAfterRejoin, nav.showSelector
  ├─ GalleryCoordinator ── reads CameraSessionInfo, GalleryQueue ; ─▶ GalleryActions, GalleryPagination, MediaStorageResolver
  ├─ DownloadCoordinator ── reads GalleryQueue, TransferGate ; Action6AutoImportCoordinator shares TransferGate
  ├─ RtmpCoordinator ─events─▶ banner.render, scan.start, nav.showSelector
  ├─ GpsSyncCoordinator ─▶ connection.teardown, rtmp.stop, banner.render, dashboard.render
  └─ RemoteDashboardCoordinator ─▶ gps.start, list (roster), SettingsDialogs, CameraWakeController, DashboardCameraMenu
```

Read-only interfaces (so no unit reaches into another's fields):

- `CameraSessionInfo` (implemented by `ConnectionCoordinator`): `model`, `modelId`, `brand`, `address`, `ssid`, `datalink`, `status`, `pillName()`, `isNano`. Read by gallery, pagination, actions, auto-import, download, `RtmpCoordinator` (none), `MediaStorageResolver` (`model.singleSdStorage`).
- `ScanResults` (implemented by `ScanCoordinator`): `isScanning`, `lookup(mac): ScannedCamera?`, `all(): List<ScannedCamera>`, `modelIdFor(mac): Int?` (used by `renderDashboard` 603-604). Read by list, connection (`discovered[device.address]` 1581), dashboard.
- `CameraRoster` (implemented by `CameraListCoordinator`): `rows: List<CamRow>`, `saved: SavedCameras`. Read by dashboard, settings (battery sources 350-356), GPS (post-resume 928-930), wake, camera menu.
- `GalleryQueue` (implemented by `GalleryCoordinator`): `selectedCount()`, `selectedEntries()`, `selectedKeys()`, `dequeuePaths(...)`. Read by download, bulk delete.
- `TransferGate` (declared in `DownloadCoordinator.kt`): `running`, `begin()`, `end()`, `onChanged`. Shared by download and auto-import exactly as the single `downloadRunning` flag is today (2637, 2733).
- Each of `RtmpCoordinator`, `GpsSyncCoordinator`, `ConnectionCoordinator`, `ScanCoordinator`, `TransferGate` contributes its flags to a `BusySnapshot` the Activity assembles on demand (`fun busy(): BusySnapshot`).

Callback interfaces (indicative members; each maps to a call site that exists today): `ScanCoordinator.Events` (`onCamerasChanged` 2766, `onScanStarting` 1121-1124, `onScanStateChanged` 1128, `onAutoPick` 1134, `onShortcutCameraSeen` 2774-2781); `CameraListCoordinator.Routes` (`connect` 1195, `livestream` 1214, `gps` 1235, `forgotten`); `ConnectionCoordinator.Events` (`mediaListed` 2035-2038, `linkLost` 2930-2956, `selectorRequested` in `onWifiJoinFailed` 2043-2085); `RtmpCoordinator.Events` (`stateChanged` → banner in `startRtmp` 1453-1499 and the listener 1504-1552, `ended` → rescan 1549, `selectorRequested` in `startRtmp`); `GalleryCoordinator.Events` (`queueChanged` → download FAB 2229-2244, `unreachable` → `reportUnreachable` inside `showGrid` 2112-2182).

`showGrid` (2112-2182) mixes three concerns in one sequence: connection-complete bookkeeping (progress 100, save camera, refresh shortcuts), navigation, and grid construction. Order is preserved by calling out in the same order: `connection.onMediaListed()` (progress 100, `savedCameras.save`, `CameraShortcuts.refresh`), `nav.showGallery()`, pill render, `applyOrientationChrome`, `resetChips` (unless `preserveFilters`), then the grid build.

### 5. Pure pieces under test

a. `LaunchHooks` (`LaunchHooks.kt`). `LaunchHooks.read(extras: LaunchExtras)` where `LaunchExtras` is `string(key)`, `bool(key)`, `int(key)`; the Activity adapts its `Intent`. Fields: `pin`, `noJoin`, `noWriteRefresh`, `pageForce`, `pageSize`, `pageAuto`, `autoScan`, `wifi`, `ssid`, `pass`, `offload`, `pick`, `shortcutMac`. Derived: `special = shortcutMac != null || wifi || autoScan || offload` (the expression at 319-321, 460-461, 925-926) and `hookDriving = autoScan || offload || wifi` (861-863). The three `special` call sites read `LaunchHooks.read(IntentExtras(intent))` at use time, so `onNewIntent`'s `setIntent` (872) still takes effect. The value hooks (`pin`, `noJoin`, `pageAuto`, `ssid`, `pass`, `pick`, `autoScan`, `offload`) are read once from the creation intent in `onCreate`, as today, and stored (`creationHooks`); a later intent never changes them. Defaults stay `"OsmoNano-C2D8"` for `ssid` and `""` for `pass` (840-841). Applying `nowriterefresh`, `pageforce` and `pagesize` to `CameraSession.debug*` stays in `onCreate`.

b. `BusySnapshot` (`BusySnapshot.kt`). A data class of the flags in play: `foreground, uiAlive, reopening, special, dashboardVisible, controlsUnlocked, gpsLocked, pendingGpsTarget, connecting, pendingScan, scanning, downloadRunning, resumeOnRejoin, datalinkHeld, sessionInFlight, wifiUp, joinerHeld, gattHeld, rtmpBusy, rtmpStreaming, recentSleepReady`. `dashboardVisible` is `dashboard?.visibility == VISIBLE` and `controlsUnlocked` is `dashboard?.controlsLocked == false`, so a missing dashboard blocks wake, as at 534-537. Three functions reproduce, term for term, the expressions at 313-327, 457-465 and 534-537: `blocksAppearanceRecreate`, `blocksFirstRunGuide`, `blocksWake`. Behaviorally the subsets differ on purpose (for example, the guide ignores `datalinkHeld`, `gattHeld`, `joinerHeld`), so they are three functions, not one `isBusy()`.

c. `OffloadState` (`OffloadState.kt`). Plain Kotlin holding `offloadMode`, `offloadTriggered`, `connecting`, `wifiUp`, `datalinkStarted`, `wifiRejoins`, `resumeDownloadOnRejoin`, `lastPairStatus` (default -99), `credsRequested`, `activateState` (default -1), `reqSeen`, plus the identity and join fields that teardown must NOT clear: `offloadSsid`, `offloadPass`, `brand`, `model`, `modelId`, `address`, `wpa3FallbackDone`, `cameraBindFailure`, `cameraUnreachable`. `resetForTeardown()` clears exactly the first group (the assignments at 1323-1329; the `lastPairStatus`/`credsRequested`/`activateState`/`reqSeen` line at 1329 is the one that is easiest to drop). It also carries `saysNotActivated()` and `activateStateName()` (251-258), which are pure.

### 6. One behavior-neutral de-duplication: `RowGuards`

`onCamRowClick` (1182), `onCamRowLivestream` (1199) and `onCamRowGps` (1217) each begin with the same GPS-locked toast and, for the first two, the same RTMP-busy toast, then the same not-in-range toast with different conditions (`device == null` for tap and stream, `device == null && !saved` for GPS) and a different RTMP action for GPS (a dialog, not a toast). `RowGuards` exposes `sessionBlocked(): Boolean` (GPS-locked toast, then RTMP toast, in that order; used by tap and stream only) and `notInRange(row)` (the `camera_not_in_range` toast only; each caller keeps its own condition). GPS does not use `sessionBlocked`: it checks `model.gpsSync`, then the GPS-locked toast, then rejects only `device == null && !saved` (a saved out-of-range camera still starts GPS sync), and only then, if RTMP is active, shows the stop-RTMP-first confirmation dialog (1217-1239). Order, texts, `Toast.LENGTH_SHORT` and conditions are unchanged for all three. This is the only place where code is merged rather than moved, and it exists so that the out-of-range change edits one file instead of three. Alternative considered: leave three copies and let that change edit three units. Rejected: three owners for one rule.

### 7. Launchers, lifecycle and ordering

- The four `registerForActivityResult` calls keep their order and remain property initializers in `MainActivity`, which constructs the owning units in that order: gallery (preview), scan (enable Bluetooth), `WifiDatalinkFlow` (Wi-Fi panel), `CameraWakeController` (wake permission). A launcher-owning unit is property-initialized with `(host)` only, registers its launcher from `host.activity`, and receives its views and collaborators later through `bind(...)` in `onCreate`; units without a launcher take everything in their constructor. Rejected alternative: keep the launchers in `MainActivity` and pass `launch` lambdas: it leaves every unit with a hidden Activity dependency.
- `onRequestPermissionsResult` stays in `MainActivity`. It forwards `REQ_GPS_PERMS` to `GpsSyncCoordinator` and `REQ_PERMS` to `ScanCoordinator` and keeps `super` first. The two request-code constants move to one `internal object MainRequestCodes`.
- `onDestroy` (903-920) keeps its order: dismiss dialogs, `datalinkGen.incrementAndGet()`, `super.onDestroy()`, stop keepalive, close datalink, stop RTMP, stop scanner, disconnect and close GATT, release joiner, shut down loaders. It becomes `parts.forEach { it.onDestroy() }` only if the order is preserved by the list order; otherwise explicit calls.
- `onStart`/`onStop` keep `main.post(dashboardBatteryTick)`, the dashboard binding release and the `GpsSyncState` listener add/remove (947-960), now calling `gps.attach()` and `gps.detach()`.

### 8. Threading rules carried over

Everything runs on the main thread except: GATT callbacks (`BlePairingFlow` methods), the `ConnectivityManager` callbacks of `ApJoiner` (which hop with `main.post`, 1907, 1918, 1938), `Thread { }` workers (datalink open 1971, paging 2389, preview expand 2441, download 2735, auto-import 2639), and `cmdExec`. The move changes class, not thread: no `main.post` is added or removed, no field gains `@Volatile` (only `pendingSession` has it today, and keeps it), and `toast()` still posts.

Closures that capture render-time values must keep capturing them: `renderDashboard` captures `selection`, `target` and `groupTargets` when it binds handlers (the comment at 624 says so deliberately). `RemoteDashboardActions.bind(view, selection, target, groupTargets)` is called from each `render` with those values; it must not read the coordinator's fields at tap time.

## Seams for the later polish changes

Each row says which new file a later change edits, so the integrator can see overlap.

| Later change | Edits (new files) | Old location |
|---|---|---|
| scan feedback (window length, progress text) | `ScanCoordinator.kt` (`SCAN_WINDOW_MS`, `renderHint`), strings | `startCameraScan` 1105-1136 (literal `4000` at 1135), hint 1122 and 1175-1179 |
| out-of-range saved cameras | `CameraListCoordinator.kt` (row tap), `RowGuards.kt` (`notInRange`) | 1182-1197, 1199-1239 |
| Action 6 import feedback | `Action6AutoImportCoordinator.kt` (and `Action6PhotoImporter.kt`) | 2628-2659 |
| download failure reasons | `DownloadCoordinator.kt` (`onComplete`, result text) (and `MediaDownloader.kt`) | 2661-2748 |
| remote unavailable reasons | `RemoteDashboardActions.kt`, `RemoteDashboardCoordinator.kt` (`onCameraTapped`), `GpsSyncCoordinator.kt` (start failures) | 484-524, 611-668, 1270-1306 |
| capability hints | `RemoteDashboardCoordinator.kt` (camera model mapping to `RemoteDashboardView.Camera`), `CameraListCoordinator.kt` (`CamRow` build in `rebuild`), `RowGuards.kt` | 497-501, 676-684, 1158-1180 |
| dashboard string localization | `strings.xml` only; no code in this change's files | n/a |
| preview/trim changes | `GalleryCoordinator.kt` (`launchPreview`, `previewLauncher`) | 168-189, 2448-2455 |

## Dependencies

- Lands first with `split-camera-session`. The two share no files. This change touches these `CameraSession` / `net` symbols, and `split-camera-session` must keep them source-compatible or update the named file:
  - `CameraSession.debugNoWriteRefresh`, `debugPageForce`, `debugPageSize` (set in `onCreate` 814-834; stays in `MainActivity`).
  - `CameraSession(::logLine, datalinkPort, tcpPoke)`, `DroneSession(::logLine, port, serial)`, `MediaSession.onStatus`, `onFetchProgress`, `fetchFileList`, `handshakeOk`, `moreAvailable`, `startKeepAlive`, `fetchNextPage`, `expandBurstGroup`, `setFavorite`, `deleteFiles`, `getHighlights`, `close` (used in `WifiDatalinkFlow.kt`, `GalleryCoordinator.kt`, `GalleryActions.kt`, `GalleryPagination.kt`).
  - `MediaDownloader(this, http, ::logLine).run(jobs, listener)` and `MediaDownloader.Progress` (`DownloadCoordinator.kt`).
  - `Action6PhotoImporter(ctx, http, prefs).run(address, photos) { superseded }` returning `saved/skipped/failed` (`Action6AutoImportCoordinator.kt`).
- Every other polish change that touches the main screen depends on this one and edits only the files in the table above. If one of them must land earlier, it edits `MainActivity.kt` at the old symbols and this change rebases over it; the table gives the destination of each symbol.

## Risks / Trade-offs

- **A field loses its single owner during a partial move** → each task group moves a field together with every reader and writer, and the state-ownership rule (spec: one owner per shared state) is checked by `grep` for the field name in more than one file.
- **Idle predicates drift** (the most plausible regression: one flag dropped from one of three lists) → `BusySnapshotTest` pins each list term for term, written from the base-commit expressions before they are replaced.
- **Teardown resets a field that used to survive, or forgets one** → `OffloadStateTest` asserts both halves.
- **Launcher registration order changes** and breaks restoring a pending result after process death → Decision 7 fixes the order; the manual check includes launching the Wi-Fi panel and Bluetooth enable flows.
- **Closure capture changes** in the dashboard handlers → Decision 8; manual check taps shutter after the selection changes.
- **BLE callback thread assumptions** (unsynchronized fields) → fields move with their writers and stay plain; no `main.post` added.
- **Merge friction with peer changes** → they land after this one and the table maps symbols to new files.
- **More files, more indirection** → accepted: it is the point of the change. The interfaces are narrow and named for existing call sites, not speculative.
- **No JVM test can prove the wiring** → compile-time (each unit takes its collaborators as constructor parameters, so a missed wire does not build) plus the manual device list.

## Migration Plan

Incremental, one unit (or one tightly coupled pair) per commit, in the order of `tasks.md`: pure pieces and leaf dialogs first, then scan and list, RTMP and GPS, gallery and download, connection, dashboard, and last the composition cleanup. After each group: `bash tools/build-debug.sh` passes, the app launches, and the group's manual checks pass. Rollback is reverting the group's commit, because every group leaves `MainActivity` compiling with the remaining code in place.

## Open Questions

- Assumption recorded, no decision needed from the user: file names and interface member names in this document are guidance; the task checks (single owner, size bounds, behavior-neutral diff) are what is binding.
- Assumption: `internal` visibility is enough because everything is in one module.
