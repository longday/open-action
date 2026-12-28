# Tasks

## 1. Failure formatter and log helper

- [x] 1.1 Add pure `core/FailureLog.kt` with `describeFailure(operation, cause)` and `BoundedFailureLog(intervalMs)`; verify with new `core/FailureLogTest` covering: class name only for null/blank message, multi-line message collapsed to one line, message capped at 160 chars, first failure logged, second inside the interval suppressed, logged again after the interval, and logged again right after `succeeded()`.
- [x] 1.2 Add `FileLog.failure(operation, cause)` (logcat warning plus `FileLog.write` of `describeFailure`); verify by code inspection that it adds no coordinates, credentials or stack traces and that `FileLog` internals (`FileLog.kt:52-92`) are unchanged.

## 2. Bluetooth layer (`ble/`, `RsdkController`)

- [x] 2.1 `GattClient`: log the `close()` catch through `listener.onLog`; catch `SecurityException`/`RuntimeException` in `writeCommand`, return `false`, log through a `BoundedFailureLog(15_000)` that resets on a successful write; keep `dispatch()` silent and add the comment explaining why. Verify by inspection that no command bytes, ordering or delays changed (rows 2, 3, 7).
- [x] 2.2 `GattClient.Listener.onFailed(reason)` with a default empty body; call it from `onServicesDiscovered` for a non-success status or missing fff0 after logging the status; verify `MainActivity` and `RtmpStreamer` compile unchanged (row 5).
- [x] 2.3 `RsdkController`: override `onFailed` to call `fail(reason)`; log a rejected `writeCommand` result in `send()`; verify by inspection that GPS pushes (`sendGps`) are not logged per call (rows 5, 49).
- [x] 2.4 `OsmoScanner.stop()`: log the caught exception through `listener.onLog`; leave `start()`, `onScanFailed` and `safeName` untouched (rows 10, 12; rows 8, 9, 11 belong to `improve-camera-scan-feedback`).
- [x] 2.5 `CameraWakeAdvertiser`: log each caught exception class, the `onStartFailure` error code, the watchdog result (`started` flag), the reason for each `UNAVAILABLE`, and the `cancel()` cleanup failure; verify the `Outcome` mapping and `MainActivity` toasts are byte-for-byte unchanged by inspection (rows 13-19).

## 3. Wi-Fi join diagnostics (`net/ApJoiner.kt`)

- [x] 3.1 Make `BindFailure.vpnActive` a `Boolean?` with `describe()` printing `unknown`; log the probe failure; log the `getLinkProperties`, `rejoin` and `release` cleanup failures through `onLog`. Verify with a new `BindFailureTest` (yes / no / unknown, `socketBindError` present and absent) and by checking that `MainActivity.kt:2095-2105` compiles unchanged (rows 20, 23, 24, 26).

## 4. GPS-sync failure delivery (`rsdk/`)

- [x] 4.1 Add `GpsSyncState.FailureKind`, `Failure`, `FailureListener`, `addFailureListener`/`removeFailureListener` and `internal reportFailure`; verify with new `rsdk/GpsSyncStateTest`: a listener receives the reported failure, a removed listener does not, and a failure reported with no listener is not delivered to one added later.
- [x] 4.2 `HighlightDispatch.sendOnce` and `RecordingGroup.enqueue`: add the `onError` parameter, invoked from the existing `runCatching`; verify with extended `HighlightDispatchTest` and `RecordingGroupTest` that a throwing `send` still yields `false` / `NOT_QUEUED`, is not retried, and calls `onError` exactly once with the thrown exception (rows 44, 45).
- [x] 4.3 `GpsService.RemoteBinder`: route the five `runCatching{}.getOrDefault(false)` calls and the `requestGroup`/`requestHighlight` senders through one `attempt(operation)` helper that logs with `FileLog.failure`; verify by inspection that return values and early-return guards are unchanged (rows 36-42).
- [x] 4.4 `GpsService` start path: log and report `FOREGROUND_DENIED` / `FOREGROUND_NOT_ALLOWED` in the two foreground-start catches; log and report `CONNECT_FAILED` for `getRemoteDevice` failures; log the `transport.connect` cause before `linkLost`; add `Session.everConnected` and report `CONNECT_FAILED` or `LINK_LOST` from the `retry == null` branch of `linkLost`, leaving the sleep-pending branch silent (rows 29, 30, 34, 35).
- [x] 4.5 `GpsService` location: log provider rejections through `describeFailure`, report `LOCATION_UNAVAILABLE` once when no provider subscribes and cadence is not OFF, log the GNSS callback and last-known seed failures, and fold the duplicated stop/destroy cleanup into `releaseLocation()` that logs each cause and continues (rows 31-33, 43).
- [x] 4.6 `GpsService` companion: `start()` catches, logs and returns `Boolean`; `startOnLaunch` and `bluetoothReady` log their causes; update the two `MainActivity` `GpsService.start` call sites to use the result directly and keep the `remote_not_sent` toast (rows 46-48). Verify by inspection that no other caller of `start` exists (use `lsp` references).

## 4b. Battery telemetry (`core/BatteryHistory.kt`)

- [x] 4b.1 Replace the `Log.w` in `record`'s write/prune `onFailure` with `FileLog.failure` behind a `BoundedFailureLog(15_000)` (reset after a successful write), and log the `load` `runCatching` cause with `FileLog.failure` while still calling `receive(null)`. Verify by inspection that `BatteryHistoryDialog.kt:60` still maps `null` to `battery_history_unavailable`, that schema, retention and return types are unchanged, and that no new UI string is added (rows 52, 53).

## 4c. Highlight diagnostics

- [x] 4c.1 Correlate key requests and 00/11 replies by sequence. Log highlight reply length, status, declared count and decoded marks for live and fresh sessions. Distinguish short, failed and empty replies without changing camera commands.

## 5. UI message and strings

- [x] 5.1 Add strings `gps_failed_foreground_denied`, `gps_failed_foreground_not_allowed`, `gps_failed_connect` (`%1$s` camera), `gps_failed_link_lost` (`%1$s`), `gps_failed_location_unavailable` to `values/strings.xml`, and the same keys in `values-de`, `-es`, `-uk`, `-zh-rCN` (`strings.xml`) and `values-ru/remote_ui.xml`; no `tools:ignore="MissingTranslation"`. Verify `:app:lintDebug` reports no missing translation for these keys.
- [x] 5.2 `MainActivity`: register a `GpsSyncState.FailureListener` alongside `gpsStateListener` (add in the same place, remove in the matching teardown), post to the main thread, and show one toast per failure using the strings above; ignore it when `isFinishing || isDestroyed`. Verify by inspection that registration and removal are paired and that no failure is stored for later.

## 6. Final checks

- [x] 6.1 Run `bash tools/build-debug.sh` (unit tests, lint, assemble) and confirm the per-site table in `design.md` has no remaining unhandled `catch`/`runCatching` in the audited files: `grep -nE "runCatching|catch \(" ble/*.kt net/ApJoiner.kt rsdk/GpsService.kt rsdk/HighlightDispatch.kt rsdk/RecordingGroup.kt` shows only rows classified 4, 5 or with a log call.

## Manual device checks

- [x] M.1 Start GPS sync with a camera that is off and in range: after the connect timeout the main screen shows the "couldn't connect" message naming the camera, and the saved log has the cause line.
  - Android 37: stopping a virtual BLE advertiser after discovery produced two GATT timeouts, a named error on the main screen and `Remote: slot 1, CONNECT timeout` in the saved log.
  - Samsung, sleeping Action 6 in range: the dialog named the camera after two MTU disconnects and again after manual retry reached the 40-second approval timeout. The saved log distinguished `MTU disconnected status=22` from `Camera didn't approve the R-SDK connection`.
- [x] M.2 Connect a camera, walk out of range until the retries are used up: the "lost connection" message appears; turning the camera off through the sleep button shows no failure message.
  - Samsung, Action 6: Sleep returned code 0 without a failure message. CI APK `1d230a7`, Android 37: disabling the virtual camera's radio during GPS writes exhausted all three retries and showed “Потеряна связь с …” with the device address. The notification cleared.
- [x] M.3 Verify Bluetooth access loss during GPS transmission in two separate scenarios (#10): a full Nearby devices revoke ends the process without an app crash, and AppOps denial in a running process logs the first failure and at most one repeat per 15 s until access returns. A full revoke with the process surviving was not observed.
  - Physical Samsung, Android 37: the system terminated the process for a permission change before another GPS push. Restoring the grant allowed reconnection and successful GPS writes.
  - CI APK `1d230a7`, Android 37: revoking `BLUETOOTH_CONNECT` killed the process (`permissions revoked`) before the next push. Denying the UID's Bluetooth connect operation instead produced one `GPS: push rejected (status=9)` before recovery began 11 s later. Writes resumed after access was restored. No crash, but the denial window did not span two log intervals.
  - `FailureLogTest.suppressesRepeatsUntilIntervalExpiresOrWriteSucceeds` passed: the JVM policy suppressed a repeat at 14,999 ms, allowed one at 15,000 ms and reset after a successful write. This does not verify a second interval on the device.
  - Android 37, virtual camera sending status every 900 ms: denied the UID's Bluetooth connect operation for 38.6 s on local debug and 38.4 s on CI `1e2ad54` (APK hash matched Samsung). No GPS writes reached the camera during denial. Three `GPS: push rejected (status=9)` entries were 15.054 and 15.067 s apart locally, 15.042 and 15.051 s on CI. Both processes stayed connected and resumed GPS writes after access returned. Full permission revocation on CI ended the process with `PERMISSION CHANGE` before the next push.
- [x] M.4 Deny location permission and start GPS sync: the "location unavailable" message shows once and the notification reads "not healthy".
- [x] M.5 Trigger the wake advertisement with Bluetooth off, then with advertising unsupported: the existing toasts show and the log names the cause.
  - CI APK `c51fe27`, Android 37 emulator: with Bluetooth off, Try to wake showed “Bluetooth advertising is unavailable.” and saved `Wake: adapter off or missing`.
  - CI APK `1e2ad54`, Android 37 emulator, Bluetooth on: injected a null `advertiser` with JDWP at `CameraWakeAdvertiser.kt:53` before starting advertising. Captured the same toast and verified `Wake: no advertiser` in the saved file on both attempts. This tests the app's null handling, not a controller lacking advertising support.
- [x] M.6 Join the camera Wi-Fi with an always-on VPN that blocks bypass: the log shows `VPN active: yes` and the single-socket error; with the probe unavailable it shows `unknown`.
  - CI APK `1d230a7`, Android 37: the Wi-Fi-only camera flow on AndroidWifi with an offline always-on VPN and lockdown logged `bindProcessToNetwork=false`, `VPN active: yes` and socket `EPERM`. Stopping the tunnel between reading the active network and querying its capabilities logged `network capabilities unavailable` and `VPN active: unknown`.
- [x] M.7 Start sync from a launch-time reconnect while the app is backgrounded (system refuses the foreground start): the log names the exception class and no crash occurs.
  - CI APK `1d230a7`, Android 37: paused a cold launch at `GpsSyncCoordinator.connectEnabled` before `startOnLaunch`, pressed Home and resumed once the UID reached `LAST_ACTIVITY`. The log contained `GPS sync: start service failed: ForegroundServiceStartNotAllowedException`; the process survived with no crash or service notification.
