# Proposal

## Why

`MainActivity.kt` is 3035 lines and owns every main-screen concern at once: BLE scan, the camera list, BLE pairing, the Wi-Fi/datalink join, the media grid, downloads, RTMP, GPS sync, the remote dashboard and five settings dialogs, all sharing roughly 60 mutable fields. The next batch of polish changes (scan feedback, out-of-range saved cameras, import feedback, remote-unavailable reasons, capability hints, download-failure messages) would all edit this one file, collide with each other, and cannot be verified without a device because nothing in it is separable enough for a JVM test.

This change cuts the file into cohesive units first, with no behavior change, so each later polish change lands in its own file. See `design.md` for the unit boundaries and the line ranges that move.

## What Changes

- Extract coordinators from `ui/MainActivity.kt` into a new package `dev.konraditurbe.osmosis.ui.main` (directory `app/src/main/java/dev/konraditurbe/osmosis/ui/main/`): scan, camera list, connection/offload (BLE pairing flow, Wi-Fi + datalink flow, facade), gallery (grid, pagination, long-press actions, storage resolver), download, Action 6 auto-import, RTMP, GPS sync, remote dashboard, camera wake, lock banner, and settings dialogs (appearance, GPS cadence, shooting mode, dashboard options, guide, battery history, log export).
- Move the pure, decision-only pieces behind small classes that JVM tests can reach: launch-extra interpretation, the three "is the app idle" predicates, and the set of fields reset by a session teardown.
- Leave `MainActivity` as a composition root plus lifecycle forwarding, system bars, back handling, screen switching and permission-result routing, targeting about 500 lines.
- Add JVM unit tests for the three pure pieces only; no other new tests.
- No change to camera protocol bytes, command sequences or timing, to `strings.xml` or any translation, to the manifest, to layouts, or to persisted preference files and keys.
- Non-goals: any new feature or visible behavior; fixing the issues the later polish changes address (scan window length, out-of-range tap, silent import failures, and so on); touching `CameraSession.kt`, `MediaDownloader.kt`, `Action6PhotoImporter.kt`, `CameraListAdapter.kt` or `RemoteDashboardView.kt`; introducing DI frameworks, ViewModels, coroutines or Compose; changing threading (BLE callbacks stay off-main exactly where they are today).

## Capabilities

### New Capabilities
- `main-screen-structure`: the contract that the main screen keeps its launch, idle-gating, teardown, persistence and protocol behavior while its responsibilities are separated into independently editable units.

### Modified Capabilities

(none: `openspec/specs/` is empty; this is the first spec)

## Impact

- Code: `app/src/main/java/dev/konraditurbe/osmosis/ui/MainActivity.kt` shrinks; about 30 new files under `ui/main/`; three new test files under `app/src/test/java/dev/konraditurbe/osmosis/ui/main/`.
- Ordering: lands first, together with `split-camera-session`. Every later change that touches the main screen edits the new files, not `MainActivity.kt`.
- Risk: state that was implicitly shared through one class now crosses unit boundaries; the design lists each shared field and its single owner.
- Verification: `bash tools/build-debug.sh` after every task group (unit tests, lint, assemble), plus the manual device checks in `tasks.md`.
