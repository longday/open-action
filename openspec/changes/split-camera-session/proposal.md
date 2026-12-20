# Proposal

## Why

`app/src/main/java/dev/konraditurbe/osmosis/camera/CameraSession.kt` is 2635 lines and holds six unrelated concerns in one class: session lifecycle and keep-alive, list pagination, per-file commands (delete, favourite, highlights, burst expand), CompositePack manifest decoding, wire-frame readers, and status scanning. Every other polish change in this batch (and every future camera-model fix) has to edit this one file, merge-conflicts on it, and can only be tested through a handful of `internal ...ForTest` seams bolted onto a socket-owning class. Splitting it first, with no behaviour change, makes the later changes small, reviewable and testable on the JVM.

## What Changes

- Split `CameraSession.kt` into focused units in the same package (`dev.konraditurbe.osmosis.camera`), moving code verbatim and renaming nothing on the wire:
  - **Pure wire readers/builders** — list frame reassembly and answer classification, list/group query builders (`ListWire`), the list-transfer state machine (`ListTransfer`, `Answer`).
  - **Manifest decoding** — CompositePack decoder, record field reader, flat-scrape fallback (`ManifestDecoder`, `RecordReader`, `FlatManifestScrape`).
  - **Pagination** — pure per-page step and end-of-list rules (`Pagination`) plus the per-session cursor/dedup/slice bookkeeping and per-store split (`ListingState`).
  - **Media commands** — delete/favourite/highlight payloads and reply decoding (`MediaCommands`), and the delete/favourite/highlight flows (`MediaOps`).
  - **Status decoding** — the datagram-level DUML status frame scanner (`StatusFrames`); the per-frame decoder stays in the shared `DumlSession` because drones use it too.
  - **Session lifecycle** — playback-mode hold (`PlaybackMode`), the inline command queue (`InlineCommandQueue`), and the list I/O flows (`MediaListing`). `CameraSession` shrinks to construction, registration, the keep-alive loop, teardown, the five `@Synchronized` entry points and the debug flags.
- Introduce one internal seam, `SessionHost`, through which extracted I/O units reach the socket and session lifecycle. `CameraSession` supplies it through a private adapter object; JVM tests implement it with a scripted fake.
- Move `u32le` from `DumlSession` to `DumlTransport`'s companion (next to `le32`/`hex`) so pure units can use it; `DumlSession.u32le` delegates like its sibling pass-throughs.
- Replace the `*ForTest` seams on `CameraSession` with direct calls into the new units, and migrate the 21 test files (20 under `camera/` plus `core/VideoFormatsTest.kt`) that use them. Add characterization tests where coverage is missing (status scanner, per-store slice info, group-expand and highlight bytes, list-flow frame sequences, delete never re-sent).
- Non-goals: no protocol byte, command order or timing change; no new feature; no change to `DroneSession`, `MainActivity`, or `MediaSession`; no consolidation of the repeated "tear down the keep-alive, open a fresh session" preamble beyond naming it; no change to log text.

## Capabilities

### New Capabilities
- `camera-session-structure`: the observable contract that a structural split of the Osmo camera media session leaves behaviour untouched — same wire traffic, same decoded file lists, same pagination outcomes, same public session contract — and that decoding, payload building and pagination rules stay verifiable without a live socket.

### Modified Capabilities

(none — `openspec/specs/` holds no capability for the camera session yet; this change adds one and alters no existing requirement.)

## Impact

- Code: `app/src/main/java/dev/konraditurbe/osmosis/camera/CameraSession.kt` (shrinks from 2635 lines), fifteen new files beside it, `net/DumlTransport.kt` (+`u32le`), `net/DumlSession.kt` (`u32le` delegates; KDoc), KDoc link updates in `core/CameraFile.kt`, `drone/DroneManifest.kt`, `docs/01-protocol-map.md`, `tools/hexdump_to_bin.py`.
- Tests: `app/src/test/.../camera/*` (21 test files migrated incl. `core/VideoFormatsTest.kt`; `net/StorageStatusTest.kt` is unchanged, it uses `applyStatusFrameForTest`), plus new test files.
- APIs: none public. `MainActivity` keeps constructing `CameraSession(::logLine, port, tcpPoke)` and setting `CameraSession.debugNoWriteRefresh/debugPageForce/debugPageSize` unchanged.
- Ordering: must land before any other change that edits `CameraSession.kt`; see design.md "Dependencies".
