# Tasks

Record software results and remaining physical checks in each linked issue. Run the relevant JVM tests for every behavior change and verify changed Views on Android, including all six resource sets with lint. A pending physical check does not block unrelated groups.

## 1. Background downloads (#18)

- [x] 1.1 Extract run ownership and explicit new-original, existing, trimmed and failed outcomes from DownloadCoordinator and MediaDownloader. Test duplicate starts, burst member identity and late callbacks after cancellation.
- [x] 1.2 Journal ordered work, Prepare intent and publication state. Test process restart, path collisions across cameras and storage, stale legacy rows, ignored Range and a crash between publication and acknowledgement.
- [x] 1.3 Move worker and active AP ownership into a user-started dataSync service. Test rebind, AP and BLE loss in both orders, timeout, retry exhaustion and release without extending a drone lease.
- [x] 1.4 Connect Files and the ongoing notification to one progress stream with filename, item counter, bytes, pause, resume and cancel. Verify lock-screen privacy, denied notifications, stale actions, rotation and notification return on Android.
- [x] 1.5 Integrate explicit Close app and one-time Prepare delivery. Test cancellation while paused or reconnecting, partial batches, ordinary downloads and completion while backgrounded; verify no surprise launches or restarts.
- [x] 1.6 On a phone and camera, lock the screen during a sustained batch, interrupt the link, then recover and compare original bytes. Record service cleanup and partial visibility in #18.

## 2. Downloaded marks (#19)

- [x] 2.1 Consume 1.1 outcomes in gallery-session state. Test fresh original versus skipped, trim, failed, pending and cancelled outputs, transient rejoin and a new session.
- [x] 2.2 Render an accessible mark independent of selection. Verify recycling, burst members, filters, pagination, preview return and a clean relaunch on Android; attach results to #19.

## 3. Shooting details (#20)

- [x] 3.1 Read exposure fields from existing JPEG heads. Test both byte orders, zero EV, invalid denominators, truncated input and unchanged request counts.
- [x] 3.2 Implement bounded video and verified aircraft metadata reads. Test size and request limits, missing tracks, malformed samples and unsupported models with sanitized fixtures.
- [x] 3.3 Present available fields in preview. Verify units, missing data and fast navigation without stale values on Android. Compare with known still, video and aircraft files in #20.

## 4. Companion discovery (#21)

- [x] 4.1 Integrate owner-selected Android association with manual scanning fallback. Test unsupported APIs, cancellation, revoked permissions and preservation of existing cameras.
- [x] 4.2 Route presence through normal pairing and reconnect decisions. Test duplicate sightings, auto-connect off, explicit disconnect, removal of one of two cameras and Close app.
- [x] 4.3 Verify localized system handoff on Android and record physical pairing, removal and reappearance separately in #21.

## 5. Direct USB-C import (#22)

Delivered by `add-export-wizard`: Android mounts the camera in USB mode as drives, so the app reads a folder the owner allows and needs no USB interface of its own. Cable access is in **Export from camera**, not in Files. One message covers a phone without USB host, a charge-only cable and an unsupported mode, because Android shows no drive in any of them.

- [x] 5.1 Implement host availability, explicit permission and detach handling. Test denied, unsupported, empty and stale-device cases. Record actual camera modes and interface classes on hardware before selecting a reader.
- [x] 5.2 Implement read-only listing and copy for proven interfaces using existing delivery rules. Test cancel, short reads, name collisions and unplug during file two with no partial publication.
- [x] 5.3 Verify Files and Prepare over cable without Wi-Fi, compare original bytes and confirm the source is unchanged. Record device-specific results in #22.

## 6. Older Action models (#23)

- [x] 6.1 Compare current indexed decoding and DCF addressing with Action fixtures. Cover storage, index, segment, missing paths and absence of path-only probes in JVM tests.
- [ ] 6.2 Verify original access separately on Action 1, 2 and 3. Implement only confirmed transport differences; test AP expiry, preview and interrupted download without regressing path-based cameras.
- [ ] 6.3 Record per-model list, preview, full copy and byte verification results in #23. Keep unsupported steps explicit in Files and verify the messages on Android.

## 7. Additional aircraft (#24)

- [x] 7.1 Compare Neo 2, Mini 3 and Mavic 3 fixture behavior with current discovery and session code. Test missing identities, record strides, overlapping pages and failed approval without exposing identifiers.
- [ ] 7.2 Confirm the owner-approved Neo 2 session sequence and implement verified differences. Record discovery, list, preview, original integrity and lease release in #24.
- [ ] 7.3 Independently verify Mini 3 approval and session handling. Test confirmed differences, original integrity and session cleanup; run Mavic 3 regression fixtures and record results in #24.

## 8. Xtra disconnect recovery (#25)

- [x] 8.1 Distinguish initial failure, established loss and intentional exit with current request ownership. Test late callbacks, explicit rejection, AP absence, loss during copy and cancellation against #17 behavior.
- [ ] 8.2 Verify localized retry and return controls on Android without an unsolicited password prompt. Check Xtra and Nano independently on hardware and record evidence in #25.
