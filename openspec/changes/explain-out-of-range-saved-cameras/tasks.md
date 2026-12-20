# Tasks

Prerequisite: `split-main-activity` is merged; rebase symbol locations in design.md accordingly.

## 1. Availability rule (pure, tested)

- [ ] 1.1 Add `core/SavedCameraAvailability.kt` with `ScanPhase`, `Availability`, `availability(seen, scan)`, `swipeTiles(...)`, `statusIcon(saved, availability)` and `tapOutcome(availability)`; verify with a new `core/SavedCameraAvailabilityTest.kt` covering: seen wins in every phase; unseen maps RUNNING→SEARCHING, COMPLETED→NOT_FOUND, NOT_STARTED→UNKNOWN; Stream tile only for livestream model + IN_RANGE; GPS tile for gpsSync models in every state; Delete only for saved; `statusIcon` is IN_RANGE for IN_RANGE and unsaved, OUT_OF_RANGE only for NOT_FOUND, NONE for SEARCHING/UNKNOWN; `tapOutcome` returns CONNECT / SEARCHING / EXPLAIN. Verify that `SavedCameraAvailabilityTest` passes in the `:app:testDebugUnitTest` step of `bash tools/build-debug.sh`.

## 2. Strings and translations

- [ ] 2.1 Add `res/values/saved_camera_range.xml` with the five strings from design D7 and matching files in `values-de`, `-es`, `-ru`, `-uk`, `-zh-rCN`, no `tools:ignore`; verify `tools/build-debug.sh` lint reports no MissingTranslation for them.
- [ ] 2.2 Reword `camera_not_in_range` in `values/strings.xml`, `values-de`, `-es`, `-uk`, `-zh-rCN` `strings.xml` and `values-ru/remote_ui.xml` to say the camera must be powered on and within Bluetooth range, then Rescan; verify by `git diff` that only that one line changed per file and that the `%1$s` placeholder is kept in all six.

## 3. Scan phase and CamRow

- [ ] 3.1 Add `scanPhase` to `MainActivity`: RUNNING before the first `rebuildCameraList()` in `startCameraScan`, COMPLETED in the 4 s runnable after the staleness check; verify by inspection that scan duration, scanner start/stop calls and `OsmoScanner` are untouched.
- [ ] 3.2 Add `availability` to `CamRow` and populate it in `rebuildCameraList` via `availability(seen = c != null, scanPhase)`; unsaved rows IN_RANGE; keep `inRange` for the `cameras_in_range` count; verify by inspection and that `DiffUtil` still keys on `mac`.

## 4. Dashboard tray

- [ ] 4.1 Add `availability` to `RemoteDashboardView.Camera`, pass it from `renderDashboard`, and pick the saved-card sublabel by state (UNKNOWN keeps `dashboard_saved`); verify by inspection that unsupported/link-phase labels still win and that unsaved cards still read "Nearby".
- [ ] 4.2 In `startGpsMode`, show `saved_camera_trying_anyway` instead of `dashboard_link_starting` when the target row is NOT_FOUND; verify the service start call, permissions flow and arguments are byte-for-byte unchanged by inspection.

## 5. Selector list rows

- [ ] 5.1 Add the `camState` TextView to `res/layout/item_camera.xml`; in `CameraListAdapter.onBindViewHolder` bind its text for saved IN_RANGE/SEARCHING/NOT_FOUND rows (gone for UNKNOWN and unsaved), the TalkBack state description, the status icon from `statusIcon` (NONE = `INVISIBLE` + not important for accessibility), and NOT_FOUND-only dimming; verify lint passes, that name/type/tag views keep their ids, and by inspection that no state other than NOT_FOUND shows the out-of-range icon.
- [ ] 5.2 Drive tile visibility and the three TalkBack `syncAction` calls from `swipeTiles` so both always agree; verify by the `swipeTiles` unit tests plus inspection that the stream/GPS/delete visibility lines were replaced, not duplicated.
- [ ] 5.3 Route `onCamRowClick` through `tapOutcome`: SEARCHING toast, NOT_FOUND/UNKNOWN `camera_not_in_range`; lockout checks stay first; verify by inspection of the branch order and the unit-tested mapping.

## 6. Integration

- [ ] 6.1 Run `bash tools/build-debug.sh` (unit tests, lint, assemble) and verify it exits 0 with no new lint warnings.

## 7. Manual device checks (user, CI APK)

- Launch the app with saved cameras and no scan: saved cards read "Saved camera" (not "not found").
- Tap "Find my cameras" with a saved camera switched off: cards show "Saved · searching…" during the scan, then "Saved · not found nearby" for the off camera and "Saved · in range" for a powered camera.
- Tap the off camera's card (GPS-capable model): the toast says it was not found and the app is trying anyway; the link then times out through the existing path.
- Switch the camera on, rescan, confirm the card becomes "in range" and a normal tap connects as before.
- With TalkBack, focus a not-found saved camera and confirm the state is announced.
- Long-press a not-found saved card: reorder, reconnect-on-launch, wake (if offered) and forget are present.
- Check "Saved · not found nearby" in German and Russian does not clip in the 128 dp tray card.
