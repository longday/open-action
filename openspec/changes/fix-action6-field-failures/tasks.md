# Tasks

## 1. JPEG import

- [x] 1.1 Fix streaming marker detection in Action6ImportCore. In Action6ImportCoreTest verify byte equality, split writes, no padding, 872 zeros, embedded markers, FF 00 D9, nonzero trailers, truncation and failed transfers. Check publication and duplicate handling against ACTION6-AUTO-IMPORT.md steps 1–3.

## 2. Camera connection

- [x] 2.1 Propagate GattClient setup failures and bound negotiation and discovery. Test rejected requests, no callback, timeout racing success, and stale callbacks after close with a deterministic clock.
- [x] 2.2 Apply one fresh attempt to remote, shortcut and Offload setup. Test 133 then success, status 22 before readiness, exhaustion, cancellation, permission denial and camera replacement. Verify no repeated capture or approval commands.
- [x] 2.3 Expose localized terminal failure and explicit retry in all supported locales. Verify retry retains the requested operation, diagnostics omit sensitive details and Android lint accepts resources.
- [x] 2.4 Split the 12-second link and 40-second setup deadlines. Test slow success, terminal MTU expiry including reconnect, and unchanged recovery for other transient failures.

## 3. Gallery and downloads

- [x] 3.1 Drive gallery status from the current camera connection. Test loss, stale callbacks, failed binding, successful rejoin, exhaustion and rotation. Verify connected text is absent while offline in every locale.
- [x] 3.2 Coordinate WifiDatalinkFlow and DownloadCoordinator across repeated loss. Replay two interruptions in JVM tests with both worker exit orders, late loss, HTTP-only failure, duplicate events and cancellation. Assert bounded attempts, one worker, no restart of completed or non-network failures and a usable manual retry.
- [x] 3.3 Exercise HttpClientDownloadTest and the publication path across two partial offsets. Verify range mismatch cannot corrupt output, no incomplete copy becomes visible, and recovered bytes match the source once.

## 4. Dashboard

- [x] 4.1 Trace format decoding and telemetry replacement. Fix loss of confirmed resolution; exercise NewCameraStatusTest and RemoteTelemetryTest with 4K48 HS followed by partial data, explicit changes, unknown resolution, photo mode, reconnect and camera switch.
- [x] 4.2 Correct clipped dashboard labels in Views. Check Russian and German at 360 dp width, portrait and landscape, normal and enlarged fonts. Verify every affected label and action remains visible or scrollable and touch targets do not shrink.

## 5. Integration

- [x] 5.1 Run `bash tools/build-debug.sh` on the host for combined JVM, lint and APK verification. Validate the change with `openspec validate fix-action6-field-failures --strict`.

## Manual camera checks

- Repeat cold and warm remote and Offload connections with the same phone and camera. Record first-attempt and recovered outcomes separately. Check terminal feedback and cancellation without toggling Bluetooth.
- Import the two padded photos twice on a clean import history; expect two saves then two duplicates. Confirm EXIF and original bytes, without deleting originals or resetting existing history.
- Interrupt a resumable transfer twice near 1 MB and 44 MB. Check localized status, banner and permitted notifications, selection after rotation, automatic recovery, one published copy and full decode. Check trim of a separate segment of the existing test video without replacing the source.
- Confirm stable 4K48 HS during polling, then change mode and check stale details disappear. Check Russian date formatting when older media are available.
