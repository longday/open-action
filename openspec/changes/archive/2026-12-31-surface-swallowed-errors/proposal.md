# Proposal: Surface swallowed errors

## Why

Several Bluetooth, Wi-Fi-join and GPS-sync paths catch an exception (or `runCatching`) and continue with a bare `false`, `null` or `Outcome` value. The cause never reaches the "Save logs" file, and in a few places the user sees nothing at all: a GPS-sync link that fails its first connect, or loses its camera after the retry budget, silently removes the camera; a refused foreground-service start only stops the service. Field reports from testers arrive as "it did nothing", and the log cannot say why.

## What Changes

- Define one error-reporting policy for the Bluetooth, Wi-Fi join and GPS-sync code: every failure the user can notice is logged with its cause through `core/FileLog` and surfaced in the UI; best-effort cleanup stays silent to the user but still logs its cause; expected, high-volume noise stays silent and is documented as such.
- Add a pure failure formatter (exception class, sanitized single-line message) and a `FileLog` helper that writes it to logcat and the file, so every site reports causes the same way and never writes credentials or coordinates.
- Log the cause of battery-history write and load failures (written by GPS sync, shown in the battery history dialog) in the "Save logs" file; the dialog's existing "unavailable" message stays.
- Log the cause at each audited swallow site in `ble/GattClient`, `ble/OsmoScanner` (cleanup only), `ble/CameraWakeAdvertiser`, `net/ApJoiner` and `rsdk/GpsService`, including the command-dispatch `runCatching` calls in `GpsService.RemoteBinder`, `rsdk/HighlightDispatch` and `rsdk/RecordingGroup` (they gain an `onError` hook; their return values are unchanged).
- Surface GPS-sync failures the user cannot otherwise see: foreground-service start refused, camera could not be reached or lost after retries, and no location provider available. A one-shot failure signal on `GpsSyncState` is shown by the main screen as a toast with a localized message.
- Stop reporting an unknown VPN state as "no VPN" in the Wi-Fi bind diagnostics.
- `GpsService.start` reports its own failure (returns `Boolean`) so callers stop discarding the exception with `runCatching{}.isSuccess`.
- New strings are translated into de, es, ru, uk and zh-rCN.

Out of scope (see design Non-Goals): `Action6PhotoImporter` (owned by `improve-action6-import-feedback`), `MediaDownloader` (owned by `clarify-download-failures`), scan failure surfacing and the scan window (owned by `improve-camera-scan-feedback`), camera protocol bytes, command sequences and timing, new features such as a notification for background failures.

## Capabilities

### New Capabilities
- `failure-reporting`: how failures in Bluetooth, Wi-Fi join and GPS-sync code are logged with their cause and shown to the user, and which failures stay quiet.

### Modified Capabilities

None. `openspec/specs/` has no existing capability that covers this behavior.

## Impact

- Code: `core/FileLog.kt` plus a new pure `core/FailureLog.kt`; `ble/GattClient.kt`, `ble/OsmoScanner.kt`, `ble/CameraWakeAdvertiser.kt`, `net/ApJoiner.kt`, `rsdk/GpsService.kt`, `rsdk/GpsSyncState.kt`, `rsdk/HighlightDispatch.kt`, `rsdk/RecordingGroup.kt`, `rsdk/RsdkController.kt` (GATT failure mapping only), `core/BatteryHistory.kt` (GPS-linked battery telemetry: write and load failures); `ui/MainActivity.kt` (failure toast, `GpsService.start` call sites); `res/values*/strings.xml` (and `values-ru/remote_ui.xml`).
- Tests: new `core/FailureLogTest`, `rsdk/GpsSyncStateTest`; extended `RecordingGroupTest`, `HighlightDispatchTest`; a `BindFailure.describe` test.
- Ordering: `MainActivity.kt` edits depend on `split-main-activity` landing first (see design Dependencies). No `CameraSession.kt` changes.
