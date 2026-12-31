# Design: Surface swallowed errors

## Context

Line numbers are for the base commit of this branch.

- `core/FileLog.kt` is the process-wide "Save logs" writer. `FileLog.write(String)` is a no-op unless the user turned logging on (`FileLog.kt:87-93`). It has no notion of a cause: callers format their own text. `GpsService.log` (`GpsService.kt:147-150`) and `MainActivity.logLine` (`MainActivity.kt:2960-2963`) both do `Log.i` plus `FileLog.write`; `RtmpStreamer` and `RsdkController` forward `onLog` to one of those.
- `ble/` and `net/ApJoiner` take a `Listener.onLog(String)`; `ble/CameraWakeAdvertiser` has no log sink at all.
- The audited code mixes four patterns: (a) exception mapped to an outcome that the UI already shows (`CameraWakeAdvertiser`), losing the cause; (b) exception replaced by `false`/`null` with nothing shown (`runCatching{}.getOrDefault(false)` in `GpsService.RemoteBinder`, `HighlightDispatch`, `RecordingGroup`); (c) cleanup whose failure is dropped (`GattClient.close`, `ApJoiner.release`, `GpsService.stop`); (d) expected noise (`GattClient.dispatch` parse failures, `OsmoScanner.safeName`).
- GPS sync has failures nobody sees. A first connect that fails or times out (`GpsService.kt:299-317`, `ReconnectSession.lost` returns `null` when `allowRetries` is false or the 3-step budget is used up, `ReconnectSession.kt:36-45`) ends in `removePeer`, so the camera just disappears from the dashboard. A refused foreground start (`GpsService.kt:192-203`) logs a class name and stops the service; the user already saw "starting" (`MainActivity.kt:1305`). When every location provider rejects the subscription (`GpsService.kt:241-245`) the notification only says "GPS not healthy".
- `GpsService.start` throws; both call sites wrap it in `runCatching{}.isSuccess` and show `remote_not_sent` (`MainActivity.kt:511-513`, `:1301`), discarding the exception. `startOnLaunch` does the same inside (`GpsService.kt:623-630`).
- The BLE write path has no catch: `GattClient.writeChar` (`GattClient.kt:73-86`) can throw `SecurityException` if Bluetooth permission is revoked mid-session, and `GpsService.pushTick` (`GpsService.kt:97-117`) calls it on the main thread every second, so that throw would end the process rather than report anything.
- `RecordingGroupTest.neverUsesReconnectedLinkAndDoesNotRetryQueueException` pins that a throwing `send` yields `NOT_QUEUED`, so those `runCatching` calls stay; they gain a reporting hook.
- Tests are JVM only. `FileLog` and `android.util.Log` cannot run there, so formatting and delivery logic must be pure.

## Goals / Non-Goals

**Goals:**
- One written policy (below) and a per-site decision for every swallow in scope.
- Every failure the user could notice has its cause in the log file; the ones with no on-screen trace gain a localized message.
- Pure, JVM-testable formatting, rate limiting and failure delivery.

**Non-Goals:**
- `net/Action6PhotoImporter.kt` (owned by `improve-action6-import-feedback`) and `net/MediaDownloader.kt` (owned by `clarify-download-failures`).
- Scan failure surfacing: `OsmoScanner.onScanFailed`, "no LE scanner", scan-start exceptions, permission and Bluetooth-off states, and the scan window belong to `improve-camera-scan-feedback`. Only the scanner's cleanup catch is handled here.
- Changing camera protocol bytes, command sequences or timing. `GattClient` and `RsdkController` changes only add log lines, one failure callback on a path that currently stalls (D5), and a catch around a write that currently could crash.
- New features: notifications for background failures, detecting "location services off" before subscribing, retry buttons, failure history, changing reconnect budgets.
- `stream/RtmpStreamer.kt:221` and the Wi-Fi download paths in `MainActivity`; not on the GPS/BLE-connect surface assigned here.
- Wrapping `ConnectivityManager.requestNetwork` (`ApJoiner.kt:97`) which can throw but is not swallowed today.

## Policy

Every `catch`, `runCatching`, `getOrNull`, `getOrDefault`, `getOrElse` or ignored `Boolean` result on a Bluetooth, Wi-Fi join or GPS-sync path gets exactly one class:

1. **User-facing**: the user asked for something or is relying on a running session, and it did not happen. The cause is logged (`FileLog.failure`) and the user is told, either by the outcome UI that already exists (toast/dialog) or by a new localized message. A bare `false` that already maps to the existing "Command not sent" toast counts as surfaced; only its cause is added to the log.
2. **Best-effort cleanup**: releasing a resource during stop, rejoin or teardown. Never shown; the cause is logged once; the remaining cleanup steps still run.
3. **Diagnostic probe**: a read used only to explain another failure. The failure of the probe is logged and the value is reported as unknown, never as a negative.
4. **Expected noise**: fails routinely and carries no consequence. Silent, no log, with a code comment saying why.
5. **Not a failure**: bounds-safe access (`getOrNull(i)`) or an `Outcome` that already carries the cause. No change.

Periodic paths (GPS push at up to 1 Hz) log the first failure, then at most one line per 15 s (the existing `lastHealthLog` cadence at `GpsService.kt:107-112`), and log again after one success.

Log content: operation label, exception class simple name, message with line breaks collapsed and capped at 160 chars. Labels are static text (plus a provider or camera slot); callers never pass passphrases, SSID credentials or coordinates. MAC addresses already appear in GATT logs and stay as they are.

## Decisions

### D1. `FailureLog` pure formatter and `FileLog.failure`
New `core/FailureLog.kt`:
- `fun describeFailure(operation: String, cause: Throwable): String` returns `"$operation failed: ${cause.javaClass.simpleName}[: message]"`, collapsing `\r`/`\n`/tabs to a space, trimming, capping the message at 160 chars with an ellipsis, omitting a null/blank message.
- `class BoundedFailureLog(intervalMs)` with `fun shouldLog(nowMs: Long): Boolean` and `fun succeeded()`; first call returns true, then at most once per interval until `succeeded()` resets it. Time is a parameter so JVM tests control it.

`FileLog.failure(operation, cause)` calls `describeFailure`, writes `Log.w("Osmosis", ...)` and `FileLog.write(...)`. Classes with an `onLog` sink (`GattClient`, `ApJoiner`, `OsmoScanner`) call `listener.onLog(describeFailure(...))`, which already lands in `FileLog` through every listener; classes without one (`CameraWakeAdvertiser`, `GpsService` companion, `HighlightDispatch` callers) call `FileLog.failure`. Alternative: throw the `Throwable` into `FileLog.write` with a stack trace. Rejected: the file is shared publicly and stack traces carry package paths and noise; class plus message is what testers need.

### D2. Command dispatch keeps `runCatching`, gains `onError`
`HighlightDispatch.sendOnce` and `RecordingGroup.enqueue` get a trailing `onError: (Throwable) -> Unit = {}` parameter invoked from the existing `runCatching` (`.onFailure(onError)`); results unchanged. `GpsService.RemoteBinder` passes `{ FileLog.failure("Remote: <operation>", it) }` and its own five `runCatching{}.getOrDefault(false)` get the same hook through one private helper `attempt(operation) { ... }`. The UI already turns `false`/`NOT_QUEUED` into the `remote_not_sent` toast, so these are class 1 with the cause added. Alternative: remove `runCatching` and let `GattClient.writeCommand` be the only catch. Rejected: `RecordingGroupTest` pins the current contract and other senders may throw.

### D3. `GattClient` write path
`writeCommand` catches `SecurityException` and `DeadObjectException`-style `RuntimeException`s around `writeChar`, returns `false`, and reports through a `BoundedFailureLog` (15 s) so `pushTick` at 1 Hz cannot flood the file. A successful write calls `succeeded()`. `close()` logs its catch (class 2). `dispatch()`'s `catch (_: Exception)` stays silent (class 4): R-SDK frames are not DUML and every one fails `DjiMessage.fromBytes`; the raw bytes are still delivered, and `RsdkController.onNotification` already logs unparseable frames with a cap (`RsdkController.kt:137`).

### D4. `RsdkController.send` logs a rejected write
`RsdkController.send` ignores the `Boolean` from `writeCommand` (`RsdkController.kt:67-69`); a refused connection request then looks like a 40 s approval timeout with no cause. It logs `R-SDK: write rejected (cmdSet/cmdId)` when the result is false. Only one-off handshake and subscription sends use `send`; GPS frames go through `sendGps`, so this cannot flood.

### D5. GATT discovery failure ends the attempt with a reason
`onServicesDiscovered` ignores `status` and, when fff0 is missing, logs and stops (`GattClient.kt:108-118`): the link then waits for the caller's 50 s timeout. `GattClient.Listener` gains `fun onFailed(reason: String) {}` with a default no-op body, so `MainActivity` (offload) and `RtmpStreamer` are unchanged. `onServicesDiscovered` logs the status and calls `onFailed("Camera services not found (status=N)")` for a non-success status or a missing fff0. `RsdkController` overrides it to call its existing `fail(reason)` (`RsdkController.kt:244`), which disconnects and reaches `GpsService.linkLost` with the real reason. Assumption recorded below: this shortens only a path that cannot recover on its own. Alternative: only log. Rejected as the weaker answer to "surface"; kept reversible because the change is one override.

### D6. GPS-sync failures reach the UI through `GpsSyncState`
`GpsSyncState` gains:
- `enum class FailureKind { FOREGROUND_DENIED, FOREGROUND_NOT_ALLOWED, CONNECT_FAILED, LINK_LOST, LOCATION_UNAVAILABLE }`, `data class Failure(kind, cameraName: String?)`, `fun interface FailureListener`, `addFailureListener/removeFailureListener`, and `internal fun reportFailure(f: Failure)`.
- Delivery is fire-and-forget to current listeners; with none attached nothing is retained. A queue would show a stale "lost connection" minutes later when the user next opens the app, and the log already holds the cause.

`GpsService` reports:
- `FOREGROUND_DENIED` from the `SecurityException` catch and `FOREGROUND_NOT_ALLOWED` from the `IllegalStateException` catch (`GpsService.kt:192-203`), in addition to a cause line.
- `CONNECT_FAILED(name)` when `getRemoteDevice` fails for a requested camera (`:207-210`) and when `linkLost` removes a peer whose link never connected (`:317`). "Never connected" is a new `Session.everConnected` flag set in the `onConnected` callback (`:265`); `Session.phase` cannot tell, because a launch-time reconnect passes through `RECONNECTING` without ever having been `ACTIVE`.
- `LINK_LOST(name)` when `linkLost` removes a peer that had connected at least once because the retry budget ran out (`:317`).
- `LOCATION_UNAVAILABLE` when `live.isEmpty()` with cadence not OFF (`:241-247`).

It does not report when `session.sleep.pending` removes the peer (`:310-313`, a user-requested sleep), on `disconnectSelected`, `ACTION_STOP`, or `stop()`.

`MainActivity` registers a `FailureListener` next to `gpsStateListener` (`MainActivity.kt:115`, registered `:952`), posts to the main thread and shows `toast(getString(...))`; messages in `res/values*/strings.xml` (Russian beside `values-ru/remote_ui.xml`). Alternative: `Toast` from the service. Rejected: the service has no resumed-Activity signal and Android 11+ suppresses text toasts from background apps; the Activity listener shows the message only when someone can see it. Alternative: persistent notification when no UI is attached. Rejected here as a new feature (Non-Goals); see Open Questions.

### D7. `GpsService.start` owns its failure
`GpsService.start` (`GpsService.kt:632-636`) wraps `startForegroundService` in a `try/catch` that calls `FileLog.failure("GPS sync: start service", e)` and returns `Boolean`; `startOnLaunch` (`:623-630`) uses the same code path instead of `runCatching{}.isSuccess`, and `bluetoothReady` (`:616-621`) logs when its probe throws. The two `MainActivity` sites become `!GpsService.start(...)`; their `remote_not_sent` toast stays because it is the existing user-facing outcome.

### D8. Wake advertising logs the platform cause
`CameraWakeAdvertiser` keeps `Outcome` and the existing toasts. Each catch and each non-`ATTEMPTED` outcome logs through `FileLog.failure`/`FileLog.write`: the exception class, the `AdvertiseCallback` error code (`onStartFailure(errorCode)` is currently ignored, `:56-60`), and "no advertiser" vs "adapter off" for `UNAVAILABLE`. The watchdog (`:61-66`) logs whether the advertisement had started. `cancel()` logs its `runCatching` (class 2).

### D9. `ApJoiner` diagnostics
`BindFailure.vpnActive` becomes `Boolean?` (null = probe failed), `describe()` prints `unknown`, and the probe failure and the `getLinkProperties` failure are logged through `listener.onLog`. `BindFailure` has two readers: `describe()` and nothing else (`MainActivity.kt:2095-2105` only tests for null and logs `describe()`), so the type change is local. Cleanup `runCatching` calls in `rejoin` and `release` log through `onLog`. `onUnavailable` already reaches the UI (`:86-88`).

### D11. GPS-linked battery history
`BatteryHistory` is written from `GpsService` (phone tick at `GpsService.kt:79`, camera level at `:280`, gap marker at `:336`) and read by the battery-history dialog. Its write failure currently goes only to logcat under a different tag (`Log.w("OpenAction", …)`, `BatteryHistory.kt:65`), so a tester's "Save logs" file never shows why a chart is empty, and its load failure collapses to `null` (`:80`). Both sites switch to `FileLog.failure`; the load keeps returning `null`, so the dialog's existing unavailable message (`BatteryHistoryDialog.kt:60`) is unchanged, and the write is bounded by one `BoundedFailureLog` owned by the object and used only on its single-thread executor. No return type, schema or retention behavior changes.

### D10. `GpsService` stop/cleanup and location subscriptions
Location cleanup (`:576-577`, `:588-589`) logs each cause and continues; the two `removeUpdates`/`unregister` pairs become one private `releaseLocation()` so the logging is written once. Provider subscription (`:241-245`) keeps its log but through `describeFailure` (provider name only); `registerGnssStatusCallback` (`:246`) and the last-known seed (`:248`) log their causes, the seed once per provider at startup. If no provider subscribes, `LOCATION_UNAVAILABLE` is reported once.

## Per-site decisions

Class: 1 user-facing, 2 best-effort cleanup, 3 diagnostic probe, 4 expected noise, 5 not a failure, X other change owns it.

| # | File:line | Today | Class | Decision |
|---|-----------|-------|-------|----------|
| 1 | `ble/GattClient.kt:49` `connectGatt` | no catch; throws reach callers | 5 | No change. `GpsService.kt:300` catches it for the R-SDK path (row 34). |
| 2 | `ble/GattClient.kt:57-60` `close()` `catch (_: Exception)` | empty | 2 | Log cause via `listener.onLog(describeFailure("GATT: close", e))`; clear `gatt` as now. |
| 3 | `ble/GattClient.kt:65-70` `writeCommand` and `:73-86` `writeChar` | no catch; `SecurityException` would crash on the main thread | 1 | Catch, return `false`, log once then at most every 15 s (D3). |
| 4 | `ble/GattClient.kt:65-70` fff5 missing | logs, returns false | 5 | No change (already logged). |
| 5 | `ble/GattClient.kt:108-118` `onServicesDiscovered` status ignored; fff0 missing logs and stalls | log only | 1 | Log status; call `onFailed(reason)` (D5). |
| 6 | `ble/GattClient.kt:102` `onMtuChanged`, `:149` `onDescriptorWrite` | status logged | 5 | No change. |
| 7 | `ble/GattClient.kt:197-201` `dispatch` `catch (_: Exception)` → `null` | empty | 4 | Stay silent; add a comment that R-SDK frames are not DUML (D3). |
| 8 | `ble/OsmoScanner.kt:45` no LE scanner | logs | X | Owned by `improve-camera-scan-feedback`. |
| 9 | `ble/OsmoScanner.kt:54` `startScan` may throw | uncaught | X | Owned by `improve-camera-scan-feedback`. |
| 10 | `ble/OsmoScanner.kt:61-64` `stop()` `catch (_: Exception)` | empty | 2 | Log cause through `listener.onLog`; continue to the "stopped" line. |
| 11 | `ble/OsmoScanner.kt:122-125` `onScanFailed` | logs code | X | Owned by `improve-camera-scan-feedback`. |
| 12 | `ble/OsmoScanner.kt:128-132` `safeName` `catch (_: SecurityException)` → `null` | empty | 4 | Stay silent; the scan already requires the permission and an unnamed device is a normal result. |
| 13 | `ble/CameraWakeAdvertiser.kt:40-43` `SecurityException` → `PERMISSION` | cause lost | 1 | Keep outcome and toast; add log (D8). |
| 14 | `ble/CameraWakeAdvertiser.kt:44` null advertiser → `UNAVAILABLE` | cause lost | 1 | Log "no advertiser" vs "adapter off". |
| 15 | `ble/CameraWakeAdvertiser.kt:39` payload null → `UNAVAILABLE` | cause lost | 1 | Log "address not wakeable". |
| 16 | `ble/CameraWakeAdvertiser.kt:56-60` `onStartFailure(errorCode)` | code dropped | 1 | Log the code; outcome `FAILED` unchanged. |
| 17 | `ble/CameraWakeAdvertiser.kt:61-66` watchdog | no log | 1 | Log `started=true/false`; outcome unchanged. |
| 18 | `ble/CameraWakeAdvertiser.kt:69-79` three catches | cause lost | 1 | Log exception class; outcomes unchanged. |
| 19 | `ble/CameraWakeAdvertiser.kt:84-89` `cancel()` `runCatching` | silent | 2 | Log cause. |
| 20 | `net/ApJoiner.kt:75` `getLinkProperties` `runCatching…getOrNull` | silent | 3 | Log cause; `link` stays null (UI already logs `ip=null`). |
| 21 | `net/ApJoiner.kt:86-88` `onUnavailable` | reaches `onFailed` | 5 | No change. |
| 22 | `net/ApJoiner.kt:97` `requestNetwork` | uncaught | 5 | Not swallowed; Non-Goal. |
| 23 | `net/ApJoiner.kt:112` `rejoin` unregister `runCatching` | silent | 2 | Log cause. |
| 24 | `net/ApJoiner.kt:124-127` VPN probe `getOrDefault(false)` | reports "no VPN" on failure | 3 | `vpnActive: Boolean?`, `unknown` when the probe fails, log cause (D9). |
| 25 | `net/ApJoiner.kt:128-129` socket bind `exceptionOrNull` | message kept | 5 | No change; already carried in `BindFailure.socketBindError`. |
| 26 | `net/ApJoiner.kt:134-135` `release` two `runCatching` | silent | 2 | Log each cause. |
| 27 | `rsdk/GpsService.kt:105` `sendGps` result | `write=FAILED` every 15 s | 1 | Keep; cause now logged by `GattClient` (row 3). |
| 28 | `rsdk/GpsService.kt:179` `names.getOrNull(i)`, `models.getOrNull(i)` | index fallback | 5 | No change. |
| 29 | `rsdk/GpsService.kt:192-203` foreground start `SecurityException` / `IllegalStateException` | logs class, stops | 1 | Log through `describeFailure`; report `FOREGROUND_DENIED` / `FOREGROUND_NOT_ALLOWED` (D6). |
| 30 | `rsdk/GpsService.kt:207-210` `getRemoteDevice` `runCatching…getOrNull() ?: continue` | silent skip | 1 | Log cause; report `CONNECT_FAILED(name)`. |
| 31 | `rsdk/GpsService.kt:241-245` provider `requestLocationUpdates` `getOrElse` | logs message | 1 | Use `describeFailure`; if none subscribes, report `LOCATION_UNAVAILABLE`. |
| 32 | `rsdk/GpsService.kt:246` `registerGnssStatusCallback` `runCatching` | silent | 2 | Log cause; satellites stays 0. |
| 33 | `rsdk/GpsService.kt:248` `getLastKnownLocation` `getOrNull` | silent | 3 | Log cause per provider once at start; seed stays null. |
| 34 | `rsdk/GpsService.kt:299-301` `transport.connect` `runCatching` → "Camera connection unavailable" | cause lost | 1 | Log cause, then `linkLost` as now. |
| 35 | `rsdk/GpsService.kt:304-324` `linkLost` removes peer (`:310-313` sleep, `:317` retries exhausted) | removed silently | 1 | Sleep branch stays silent; `:317` reports `CONNECT_FAILED` if the peer never connected, else `LINK_LOST` (D6). |
| 36 | `rsdk/GpsService.kt:447-455` `request` `getOrDefault(false)` | cause lost | 1 | Route through `attempt`, log cause; `false` still shows `remote_not_sent`. |
| 37 | `rsdk/GpsService.kt:457-464` `requestGestureRecording` | cause lost | 1 | Same as row 36. |
| 38 | `rsdk/GpsService.kt:466-476` `requestSleep` | cause lost | 1 | Same as row 36. |
| 39 | `rsdk/GpsService.kt:478-484` `requestQuickSwitch` | cause lost | 1 | Same as row 36. |
| 40 | `rsdk/GpsService.kt:433-438` `requestGroup` passes `send` to `RecordingGroup` | cause lost | 1 | Pass `onError` (row 45). |
| 41 | `rsdk/GpsService.kt:491-497` `requestHighlight` via `HighlightDispatch.sendOnce` | cause lost | 1 | Pass `onError` (row 44). |
| 42 | `rsdk/GpsService.kt:510-515` `requestMode` | cause lost | 1 | Same as row 36. |
| 43 | `rsdk/GpsService.kt:576-577`, `:588-589` `removeUpdates` / `unregisterGnssStatusCallback` `runCatching` | silent | 2 | One `releaseLocation()` logging each cause (D10). |
| 44 | `rsdk/HighlightDispatch.kt:33` `runCatching { send }.getOrDefault(false)` | cause lost | 1 | Add `onError` hook (D2). |
| 45 | `rsdk/RecordingGroup.kt:17` `runCatching { dispatchRecording }.getOrDefault(false)` | cause lost | 1 | Add `onError` hook; `NOT_QUEUED` unchanged and still pinned by the test. |
| 46 | `rsdk/GpsService.kt:616-621` `bluetoothReady` `runCatching…getOrDefault(false)` | cause lost; callers toast | 1 | Log cause; callers keep their existing toast. |
| 47 | `rsdk/GpsService.kt:623-630` `startOnLaunch` `.isSuccess` | cause lost; caller toasts | 1 | Log cause (`ForegroundServiceStartNotAllowedException` is the likely one); caller keeps `remote_not_sent` (`MainActivity.kt:936`). |
| 48 | `rsdk/GpsService.kt:632-636` `start` throws; callers `runCatching{}.isSuccess` at `MainActivity.kt:511-513`, `:1301` | cause lost | 1 | `start` catches, logs, returns `Boolean` (D7). |
| 49 | `rsdk/RsdkController.kt:67-69` `send` ignores `writeCommand` result | silent | 1 | Log a rejected write (D4). |
| 50 | `rsdk/RsdkProtocol.kt:207` `p.getOrNull(37)` | bounds-safe read | 5 | No change. |
| 51 | `core/FileLog.kt:52-62`, `:71`, `:82`, `:92` internal `runCatching` | logs to logcat or drops by design | 5 | No change: the logger must not fail callers and cannot log through itself. |
| 52 | `core/BatteryHistory.kt:49-65` `record` write/prune `runCatching` with `Log.w("OpenAction", …)` only (called from `GpsService.kt:79`, `:280`, `:336` and `MainActivity.kt:344`) | logcat only, never in the file | 2 | Background write the user never asked for: stays silent in the UI; replace the `Log.w` with `FileLog.failure("Battery history: write", e)` through a `BoundedFailureLog(15_000)` (writes recur every 10 s slot while GPS sync runs), reset on success (D11). |
| 53 | `core/BatteryHistory.kt:72-80` `load` `runCatching…getOrNull()` → `receive(null)` | cause lost | 1 | Log cause with `FileLog.failure("Battery history: load", e)`; still deliver `null` so `ui/BatteryHistoryDialog.kt:60` keeps showing `battery_history_unavailable` (already user-facing). No UI change (D11). |
| 54 | `net/Action6PhotoImporter.kt`, `net/MediaDownloader.kt` | | X | Excluded; owned by other changes. |

## Dependencies

- `split-main-activity` (refactor, lands first): this change touches in `ui/MainActivity.kt` only the `GpsSyncState` listener registration next to `gpsStateListener` (`:115`, `:952`, and the matching unregister), a new `failureListener` with its toast, and the two `GpsService.start` call sites (`:511-513`, `:1301`). If those move to another file, apply the same edits at the new location.
- `split-camera-session`: no overlap; `camera/CameraSession.kt` is not touched.
- `improve-camera-scan-feedback`: both edit `ble/OsmoScanner.kt`. This change only adds a log line to `stop()`'s catch; the other change owns the listener and failure surface. Merge conflicts are textual only.
- `core/BatteryHistory.kt` is not touched by any other in-flight change.
- `explain-remote-unavailable-controls`: both edit `rsdk/GpsService.kt`, in different functions (`RemoteBinder.modeChoices` there; `request*`, `startLocation`, `linkLost`, `stop`, companion here). No semantic overlap.
- `improve-action6-import-feedback` and `clarify-download-failures`: no shared files; they own the importer and downloader.
- Localization change (existing dashboard strings only): shares `values*/strings.xml` files only; different keys.

## Risks / Trade-offs

- [`FileLog.failure` messages might carry sensitive text] → class plus capped, single-line message, static operation labels, and a requirement that credentials and coordinates are never passed; Android BLE/location exception messages carry no coordinates.
- [Toasts can be missed or stack when two cameras fail together] → one message per camera, shown only while the app is visible; the log keeps the full record. A notification for background failures is a separate feature (Open Questions).
- [D5 changes what happens when fff0 is missing: the attempt ends immediately instead of at the 50 s timeout] → only on a link that never reaches READY; `GpsService.linkLost` applies the same retry policy as a timeout, so the user-visible difference is speed and a real reason. Reverting is deleting one override.
- [`GattClient.writeCommand` now returns `false` where it would have thrown] → on a revoked permission this turns a process crash into a failed write plus a log line; callers already handle `false`.
- [`BindFailure.vpnActive` type change] → the only readers are `describe()` and the null check at `MainActivity.kt:2095`.
- [Bounded logging hides repeated identical failures] → intended; the first occurrence and the 15 s cadence preserve the diagnostic.

## Migration Plan

No data or preference changes. Rollback is a plain revert.

## Open Questions

- Should a GPS-sync link lost while the app is in the background raise a notification? Not included; it is a new surface and the foreground-service notification already shows the connection state. Decide after field reports.
- The exact exception types the platform throws for a refused foreground start differ by API level (`SecurityException`, `IllegalStateException`, and on API 31+ `ForegroundServiceStartNotAllowedException`, an `IllegalStateException` subclass); the mapping assumes that subclassing and is covered only by the manual device checks.
- Assumption: ending the attempt on a missing fff0 (D5) is acceptable for all supported models; if a camera is known to publish the service late, drop the `onFailed` call and keep the log line.
