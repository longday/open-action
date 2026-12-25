# Tasks

## 1. Capability source of truth

- [x] 1.1 Add a read-only `known: Collection<CameraModel>` accessor to `CameraModel.Companion` (`ble/CameraModel.kt`) returning the `BY_ID` values; verify `BY_ID` stays private and no existing call site changes (compile + existing `CameraModelBrandTest` and `BleAdvertTest` pass).
- [x] 1.2 Add `ble/CapabilityHints.kt` with `Limit { LIVESTREAM, GPS_SYNC }`, `unavailable(model): Set<Limit>` (driven by `model.livestream` and `model.gpsSync`) and `gpsModelNames(): List<String>` (names of `known` models with `gpsSync`, table order); verify with the tests in 1.3.
- [x] 1.3 Add `app/src/test/java/io/longday/openaction/ble/CapabilityHintsTest.kt` covering: Action 6 → none, Action 3 → GPS only, Osmo 360 → livestream only, Nano / Mavic 3 / `CameraModel.DEFAULT` / Xtra Atto → both, Xtra Edge Pro → GPS only; the per-model consistency rule (`GPS_SYNC` in `unavailable` iff `!gpsSync`, same for livestream) over `known` and Xtra-resolved variants; and `gpsModelNames()` containing "Osmo Action 6" and neither "Osmo Nano" nor any "Xtra…" name. Verify `./gradlew :app:testDebugUnitTest --tests '*CapabilityHintsTest'` passes.
## 2. Strings in six locales

- [x] 2.1 Add `res/values/capability_hints.xml` with the nine strings in design D7 (`hint_rtmp_link`, `hint_gps_cadence`, `hint_gps_models`, `hint_tile_stream`, `hint_tile_gps`, `hint_unavailable_livestream`, `hint_unavailable_gps`, `hint_unavailable_both`, `hint_trim_keyframe`), apostrophes escaped, no `tools:ignore`; verify the file parses and `%1$s` appears only in `hint_gps_models` and the three `hint_unavailable_*` strings.
- [x] 2.2 Add the same file with translations to `values-de`, `values-es`, `values-ru`, `values-uk`, `values-zh-rCN`, keeping placeholders identical to English; verify `bash tools/build-debug.sh` lint reports no `MissingTranslation` or `StringFormat` issue for these keys.

## 3. RTMP form note

- [x] 3.1 Add the `rtmpHint` TextView (12sp, `osmo_muted`, 8dp bottom margin, text `@string/hint_rtmp_link`) as the first child of the form's `LinearLayout` in `res/layout/dialog_rtmp.xml`; verify by inspection that the existing ids and the `promptRtmp` code are untouched and the note precedes the URL field.

## 4. GPS rate dialog note

- [x] 4.1 In `chooseGpsCadence` (`MainActivity.kt:367`, or `SettingsDialogs.kt` after `split-main-activity`), keep the dialog as is, then after `show()` add a non-selectable footer `TextView` to its `listView` with `hint_gps_cadence` and `hint_gps_models` (formatted with `CapabilityHints.gpsModelNames().joinToString(", ")`); verify by inspection that selecting an option, the Cancel button and the `GpsSyncState.locked` early return are unchanged.

## 5. Camera row hints

- [x] 5.1 In `CameraListAdapter.onCreateViewHolder`, set `tooltipText` on `h.stream` (`hint_tile_stream`) and `h.gps` (`hint_tile_gps`); verify the tile click listeners and the `onBindViewHolder` visibility and TalkBack-action rules (`:176-182`) are unchanged.
- [x] 5.2 In the same method add a long-click listener on `h.card`: when `CapabilityHints.unavailable(row.model)` is empty return `false`, otherwise toast `hint_unavailable_livestream`, `hint_unavailable_gps` or `hint_unavailable_both` formatted with `row.model.name` and return `true`; verify by inspection that it never alters `onTap`, swipe handling or row state, and by `CapabilityHintsTest` that the Set drives exactly the same models the tiles hide.

## 6. Trim hint

- [x] 6.1 Add the `trimHint` TextView (11sp, white at 70% alpha, `gone`, text `@string/hint_trim_keyframe`) at the end of `trimRow` in `res/layout/activity_preview.xml`, and set its visibility in `MediaPreviewActivity.updateTrimUi()` to visible iff `trimStartMs >= 0 || trimEndMs >= 0`; verify by inspection that photos, no-mark videos, chapter changes (`:406`) and the tap-to-hide overlay (`:624`) hide it and that `MediaDownloader` is not modified.

## 7. Integration checks

- [x] 7.1 Run `bash tools/build-debug.sh` (unit tests, lint, assemble) and verify it passes with no new lint warnings in the touched files.
- [x] 7.2 Verify by `git diff --stat` that no file under `duml/`, `rsdk/`, `stream/`, `camera/CameraSession.kt` or `net/MediaDownloader.kt` changed (no protocol, sequence or timing change).

## Manual device checks

- [x] M.1 (Action 6 or other streaming camera) Open the RTMP form: the note is readable above the URL field on a small phone and in German and Russian without clipping.
- [x] M.2 Open the GPS rate dialog with GPS sync stopped: footer note scrolls with the options, options still select and close the dialog, Cancel works; footer legible in dark and light appearance.
- [x] M.3 Long-press the Stream and GPS tiles (only once the camera list is reachable): the tooltip shows and a normal tap still starts the action; with TalkBack the tooltip text is announced.
  - Android 37, virtual BLE: both tooltips appeared and TalkBack sent both full descriptions to the speech engine. Taps opened the RTMP form and started GPS connection setup.
- [x] M.4 Long-press a Nano row (neither feature), an Action 3 row (livestream only) and an Action 6 row (both): the first two show the matching toast, the Action 6 shows nothing; swiping the row still reveals its tiles and a tap still connects.
  - Android 37, virtual BLE: checked all three row hints and swipe actions in More connection options. Holding Action 6 and swiping a new Nano did not start connections.
  - Samsung + physical Action 6: holding the row showed no toast and did not connect. Swiping revealed Stream and GPS Sync. Tapping the row completed pairing and opened Files.
- [x] M.5 In the video preview set only `[`, then `]`: the note appears with the first mark, stays on screen, disappears when switching to a photo or a clip with no marks; download a trim and confirm the saved clip may start before the mark, matching the note.
- [ ] M.6 Have a native speaker for each of the five translated locales read the nine strings.
