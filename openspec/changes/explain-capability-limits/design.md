# Design

## Context

Line numbers are for the working copy this change was written against; `MainActivity.kt` is `app/src/main/java/dev/konraditurbe/osmosis/ui/MainActivity.kt` (3035 lines). See proposal.md for motivation.

**What is gated today, and what the user is told.**

- Model support lives in `ble/CameraModel.kt`: `livestream` (flag, `:37-40`) is set on Osmo Action 1-6, Pocket 3, Pocket 4 and 4 Pro, and carried to Xtra rebadges except the Atto; `gpsSync` (getter, `:47`) is `rsdkDeviceId != null`, which is set only on Action 4, Action 5 Pro, Action 6 and Osmo 360, and `resolve()` clears it for every Xtra (`CameraModel.kt`, the `rsdkDeviceId = null` in `resolve`, comment "No Xtra is an R-SDK device"). `BY_ID` is private.
- The row tray hides what a model can't do: Stream only when `model.livestream && device != null` (`CameraListAdapter.kt:176-177`), GPS only when `model.gpsSync` (`:178`), with matching TalkBack actions (`:181-182`). A model with neither simply shows no tile and says nothing.
- The tiles are `item_camera.xml` LinearLayouts (`actionStream`, `actionGps`) 72dp wide, labelled by one word (`rtmp_tile` "Stream", `gps_sync` "GPS Sync"); there is no room for copy on them. The card has only a click listener (`CameraListAdapter.kt:120`).
- RTMP form: `promptRtmp` (`MainActivity.kt:1366-1432`) inflates `res/layout/dialog_rtmp.xml`, a vertical `LinearLayout` inside a `ScrollView` whose first child is the URL `EditText`. Nothing in the form mentions the lock. The lock is explained only afterwards, by `rtmp_live_banner` ("Media browsing is disabled while streaming", `strings.xml:106`), shown by `renderLock` (`MainActivity.kt:997-1013`), and by `rtmp_stop_for_gps_message` when GPS is started over a stream (`:1218-1230`).
- GPS rate: `chooseGpsCadence` (`MainActivity.kt:367-383`) builds an `AlertDialog` with `setSingleChoiceItems` over `GpsCadence.entries` (OFF, 1, 5, 10 Hz), labelled "Off" / "Up to N Hz" (`open_action_gps.xml`). `GpsCadence`'s own doc says it is a "Target GPS packet cadence, not a guarantee of new fixes or camera telemetry rate" (`rsdk/GpsCadence.kt:3`). The value is stored in prefs `gps_rate` and handed to the service only at start (`GpsService.kt:189-190`; the dialog returns early while `GpsSyncState.locked`, `:368`), so a change applies at the next start. Without location permission the service forces `OFF` (`:190`).
- Trim: marks are set in `MediaPreviewActivity.setupTrimListeners` (`:506-548`) and `updateTrimUi` (`:551-555`), which runs on every item load (`:290`) and chapter change (`:406`). The controls are in `activity_preview.xml` `trimRow` (from line 108). The export is `MediaDownloader.downloadTrimmed` (`net/MediaDownloader.kt:181-250`): `MediaExtractor.seekTo(startMs*1000, SEEK_TO_PREVIOUS_SYNC)` (`:211`) re-muxes without re-encoding, so the first sample is the keyframe at or before the start mark; samples are copied while `pts <= endUs`. Nothing in the UI says this.

**Observation (not fixed here).** `selectorGroup`, which contains the camera list, the swipe tiles and the lock banner, is set `GONE` at `MainActivity.kt:523`, `:1556` and `:1568` and never set `VISIBLE`, so on this branch the swipe tiles, the RTMP form (reachable only from the Stream tile) and the lock banner are not on screen; the dashboard is the home screen. The other polish changes reached the same conclusion for the list. The hints below are specified for the surfaces as the code defines them; the ones on unreachable surfaces cost little and become visible whenever the list is reachable again. See Open Questions.

## Goals / Non-Goals

**Goals:**

- Put one short explanation at each decision point named in the proposal, in the user's language.
- Derive "which models" from the model table, so copy and gating share one source.
- Keep all new logic that can be tested on the JVM in a pure function.

**Non-Goals:**

- No new feature: no new dialog flows, settings, first-run tour, or "learn more" screen; no new action for unsupported models.
- No change to gating, the lock banner text, `rtmp_*` / `gps_*` existing strings, the `dashboard_unsupported` card text (owned by `explain-remote-unavailable-controls`), or saved-camera state text (owned by `explain-out-of-range-saved-cameras`).
- No change to the trim algorithm: no exact-frame trimming, re-encoding, or keyframe preview. The hint describes today's behavior.
- No change to protocol bytes, command sequences or timing; no change to `GpsCadence` values or the stored `gps_rate` format.
- Not making the camera list reachable again and not adding an RTMP entry to the dashboard.
- Not translating the existing dashboard strings (localization change).

## Decisions

### D1. One pure function for "what this model can't do"

Add `ble/CapabilityHints.kt`:

```kotlin
enum class Limit { LIVESTREAM, GPS_SYNC }
object CapabilityHints {
    fun unavailable(model: CameraModel): Set<Limit>      // {} for Action 6, {GPS_SYNC} for Action 3
    fun gpsModelNames(): List<String>                    // model-table names with gpsSync
}
```

`unavailable` is `!model.livestream` → `LIVESTREAM`, `!model.gpsSync` → `GPS_SYNC`. `gpsModelNames` needs the table, so `CameraModel.Companion` gets one read-only accessor `val known: Collection<CameraModel>` returning `BY_ID.values` (no behavior change; `BY_ID` stays private). The accessor excludes Xtra variants by construction because Xtra models only exist via `resolve()`, and the copy states "Xtra versions aren't supported" explicitly; a test pins `resolve(0x0015, ..., Brand.XTRA).gpsSync == false` so the sentence cannot go stale.

*Alternatives:* hard-code the model names in `strings.xml` (rejected: two sources, silent drift when a model is added); compute inside the adapter (rejected: not JVM-testable, and the dialog needs the same list).

The English name list is passed to the string as `%1$s`; product names are not translated.

### D2. RTMP form: a muted note above the URL field

Add a `TextView` (12sp, `osmo_muted`, same style as the labels already in `dialog_rtmp.xml`, `layout_marginBottom=8dp`) as the first child of the dialog's `LinearLayout`, id `rtmpHint`, text `hint_rtmp_link`. No code in `promptRtmp` changes. Because it is the first child of a `ScrollView` dialog, it is visible without scrolling on any screen where the URL field is. Considered: a second line in the dialog title (rejected: titles are single-line and already carry the camera name), a toast on start (rejected: too late, and the banner already does that).

### D3. GPS rate dialog: a footer note under the options

`setSingleChoiceItems` cannot be combined with `setMessage` (the message replaces the list), and a custom view would replace the radio list. So after `show()`, take the dialog's `listView` and call `addFooterView(note, null, false)` with a muted `TextView` built in code from `hint_gps_cadence` followed by `hint_gps_models` (formatted with `CapabilityHints.gpsModelNames().joinToString(", ")`). `ListView.addFooterView` after the adapter is set is supported (it wraps the adapter) and is non-selectable with `isSelectable=false`. Choosing an option and the neutral Cancel button are untouched.

*Alternative:* `setCustomTitle` with the note above the list. Rejected: the title area is meant to be short and the note belongs below the choices it explains.

### D4. Tile tooltips on the swipe tiles

In `CameraListAdapter.onCreateViewHolder` (or once per holder), set `h.stream.tooltipText = ctx.getString(R.string.hint_tile_stream)` and `h.gps.tooltipText = ...hint_tile_gps`. `View.tooltipText` is API 26; minSdk is 29, so no compat layer. A tooltip shows on long-press without consuming a tap, so the tiles' click listeners (`:125-134`) keep working, and Android reports tooltip text through accessibility. The text is static per tile, so nothing is rebound per row. *Alternative:* a second label line on the tile (rejected: the tile is 72dp and fits one word) or a first-use dialog (rejected: modal and needs a "seen" preference).

### D5. Card long-press names the unavailable features

In `onCreateViewHolder` set a long-click listener on `h.card`: compute `CapabilityHints.unavailable(row.model)`; if empty, return `false` so the long-press is not consumed and nothing happens; otherwise show a toast and return `true`. The toast text is one of three strings, formatted with `row.model.name`: livestream only, GPS only, both. The wording ("isn't available on %1$s") is neutral so it is also right for an unrecognised-model fallback, which `CameraModel.DEFAULT` (neither flag set) resolves to. The adapter's `Actions` interface already routes UI effects out; since a toast needs only a `Context`, the adapter shows it directly from `h.itemView.context`. `SwipeRevealLayout` only intercepts horizontal drags (see its class doc), and a long click is a separate touch path, so swiping is unaffected; this is checked on a device (Manual device checks).

*Alternative:* put the message in the card's `contentDescription`/state description. Rejected: it is invisible to sighted users, and `explain-out-of-range-saved-cameras` already writes the card's state description; combining the two is the integrator's call, not ours to pre-empt.

### D6. Trim note inside `trimRow`

Add a `TextView` `trimHint` (11sp, white at 70% alpha on the existing `#B3000000` overlay, `gone` by default) at the end of `trimRow`, text `hint_trim_keyframe`. `updateTrimUi()` (already called for every mark change, item load and chapter reset) gets one line: `trimHint.visibility = if (trimStartMs >= 0 || trimEndMs >= 0) VISIBLE else GONE`. Being inside `trimRow`, it follows the row's existing visibility: hidden for photos (`:285`) and with the tap-to-hide overlay (`:624`). The copy states only what the code does: only the start is aligned (`seekTo(..., SEEK_TO_PREVIOUS_SYNC)`, `MediaDownloader.kt:211`), so the clip begins on the keyframe at or before `[`; the end is a timestamp cutoff (`pts > endUs` stops the copy, `:221`) and is not described as aligned. The copy gives no distance ("slightly" was dropped): the keyframe interval is not known in code, so no bound is asserted. The note may wrap to two lines; the layout does not require one line.

### D7. Strings

New file `res/values/capability_hints.xml` plus the same file in `values-de`, `-es`, `-ru`, `-uk`, `-zh-rCN`, matching the existing per-feature files (`open_action_gps.xml` and others). No existing `strings.xml` is touched, so the work does not collide with the localization change or the other polish changes. None of the new strings use `tools:ignore`, so lint's `MissingTranslation` guards completeness.

English copy (final wording for translators; apostrophes escaped as `\'` in XML):

| Name | English |
|---|---|
| `hint_rtmp_link` | Streams over the Wi-Fi network below to your RTMP server. While live, the camera's Bluetooth link stays busy, so media browsing and GPS sync are unavailable until you stop the stream. |
| `hint_gps_cadence` | The rate is an upper target for location updates sent to the camera. The real rate depends on how often your phone gets a new fix. A change applies the next time GPS sync starts. |
| `hint_gps_models` | GPS sync works on %1$s. Xtra versions aren't supported. |
| `hint_tile_stream` | Livestream to an RTMP server. Holds the camera's Bluetooth link until you stop. |
| `hint_tile_gps` | Send this phone's location to the camera. Holds the Bluetooth link until you stop. |
| `hint_unavailable_livestream` | RTMP livestream isn't available on %1$s. |
| `hint_unavailable_gps` | GPS sync isn't available on %1$s. |
| `hint_unavailable_both` | RTMP livestream and GPS sync aren't available on %1$s. |
| `hint_trim_keyframe` | Trims aren't frame-exact. The clip starts on a keyframe and may begin before your [ mark. |

Each string is one to three short sentences; none contains a protocol term the user has not already seen.

### D8. Tests

`app/src/test/java/dev/konraditurbe/osmosis/ble/CapabilityHintsTest.kt` (next to `CameraModelBrandTest.kt`), table-driven over `CameraModel.resolve`:

- Osmo Action 6 (`0x0018`) → empty; Osmo Action 3 (`0x0012`) → `{GPS_SYNC}`; Osmo Nano (`0x0019`) and Mavic 3 (`0x0070`) → both; Osmo 360 (`0x0017`) → `{LIVESTREAM}`; unrecognised `CameraModel.DEFAULT` → both.
- Xtra Edge Pro (`resolve(0x0015, null, Brand.XTRA)`) → `{GPS_SYNC}`; Xtra Atto → both.
- Consistency: for every model in `CameraModel.known` and every Xtra-resolved variant, `Limit.GPS_SYNC in unavailable(m)` iff `!m.gpsSync` (and likewise for livestream), i.e. the row's tile rule and the message cannot disagree.
- `gpsModelNames()` equals the `known` models with `gpsSync`, contains "Osmo Action 6", and contains neither "Osmo Nano" nor any name starting "Xtra".

Views, dialogs and tooltips are not JVM-testable (no instrumentation tests in this project); their acceptance is lint plus code inspection plus the manual list in tasks.md.

## Risks / Trade-offs

- [The RTMP form and swipe tiles are unreachable on this branch (see Context)] → Specify and implement anyway: the behavior is defined by the code, the cost is a TextView and two tooltips, and `explain-out-of-range-saved-cameras` and the integrator decide the list's reachability. Open Questions records it.
- [Footer view on the single-choice list may scroll or clip on small screens] → It is a non-selectable list footer, so it scrolls with the options; checked in Manual device checks. Fallback if a device renders it poorly: put the same text in `setCustomTitle`.
- [Hint copy goes stale if limits change (new model, a trim mode)] → Model lists come from the table; the trim and rate sentences are tied to `downloadTrimmed` and the service's cadence handling, named here so a future change to either revisits the copy.
- [Machine-quality translations] → Short, plain sentences; a native speaker review is a Manual device check.
- [Long-press on a card with no limit does nothing] → Intended; a message "all supported" would be noise.
- [`hint_gps_cadence` says the real rate depends on the phone getting a fix] → True of the code (`freshFix()` gate in `GpsService`); it does not promise any specific number.

## Dependencies

Landing order for the integrator:

1. After `split-main-activity` (behavior-preserving, done first). This change edits symbols that change is moving. Today they are in `ui/MainActivity.kt`; after the split they are expected in `ui/main/`: `chooseGpsCadence` and `gpsCadenceLabel` → `SettingsDialogs.kt`; `promptRtmp` (only its layout changes, so likely no code edit) → `RtmpForm.kt`. This change touches no part of `MainActivity.kt` other than `chooseGpsCadence`.
2. Does not touch `CameraSession.kt`, so it has no dependency on `split-camera-session`.
3. Shares files with other polish changes; apply in any order, rebasing the small edits:
   - `ui/CameraListAdapter.kt` and `res/layout/item_camera.xml` with `explain-out-of-range-saved-cameras` (it edits `onBindViewHolder`, `CamRow`, `item_camera.xml`; this change edits only `onCreateViewHolder`: two tooltips and a card long-click, plus no layout edit).
   - `ui/MediaPreviewActivity.kt` (`updateTrimUi`) and `res/layout/activity_preview.xml` (`trimRow`) with any download-failure UI change (`clarify-download-failures` mainly edits the downloader and result messages).
   - `ble/CameraModel.kt`: one added companion accessor; trivially mergeable.
4. New resource file per locale; no collision with `translate-dashboard-strings`, which edits `strings.xml` dashboard entries.

## Open Questions

- The camera list (`selectorGroup`) is never shown, which makes the Stream tile, the RTMP form and the lock banner unreachable on this branch (`MainActivity.kt:523, 1556, 1568`). If that is a regression rather than a decision, restoring an RTMP entry belongs in its own change; this one does not depend on it. Answering it later does not change these specs.
- Whether the card long-press message should also appear on the dashboard camera cards. Left out because that surface and its unavailable-state text belong to `explain-remote-unavailable-controls`.
