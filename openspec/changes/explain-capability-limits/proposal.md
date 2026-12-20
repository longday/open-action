# Proposal

## Why

Three features have limits the user only discovers by hitting them. An RTMP livestream holds the camera's Bluetooth link and blocks media browsing and GPS sync, but the stream form says nothing about it; the warning appears only after the stream starts. GPS sync works on a few models and its "Up to N Hz" rate is a ceiling, not a promise, but nothing says so. A trimmed download cuts on keyframes, so the saved clip can start before the chosen mark, and the trim controls don't mention it. A user who sees an unexpected result cannot tell a bug from a documented limit.

## What Changes

- RTMP form: add a short note, above the first field, saying the stream runs over the Wi-Fi network given below and that, while live, the camera's Bluetooth link stays busy so media browsing and GPS sync are unavailable until the stream is stopped.
- GPS cadence dialog: add a footer note saying the rate is an upper target (real updates depend on the phone getting fresh fixes), that a change applies the next time GPS sync starts, and which camera models GPS sync works on (Xtra versions excluded).
- Camera row swipe tiles (Stream, GPS Sync): add a tooltip on each tile that says in one sentence what it does and that it holds the Bluetooth link. Tooltip text is also exposed to TalkBack.
- Camera row card long-press: for a camera whose model cannot livestream or sync GPS, show a one-line message saying which of the two are unavailable on that model. Models that support both show nothing.
- Preview trim controls: show a short note under the transport row as soon as a trim mark is set, saying trims aren't frame-exact: the clip starts on a keyframe and may begin before the `[` mark.
- Model support is read from the existing model table by one small pure function, so the on-screen model list and the "unavailable" message cannot drift from the code that gates the tiles.
- All new copy is added in English and in de, es, ru, uk, zh-rCN.

No behavior changes: tiles, gating, the lock banner, the trim algorithm and every protocol byte stay as they are.

## Capabilities

### New Capabilities

- `capability-hints`: in-context explanations, at the point of choice, of what the model-dependent or link-holding features (RTMP livestream, GPS sync and its rate, trimmed export) can and cannot do.

### Modified Capabilities

None. `openspec/specs/` is empty, and the other polish changes own their own capabilities.

## Impact

- Code: `ble/CameraModel.kt` (one read-only accessor for the model table), a new `ble/CapabilityHints.kt`, `ui/CameraListAdapter.kt` (tile tooltips, card long-press), the RTMP form and GPS cadence dialog now in `ui/MainActivity.kt`, `res/layout/dialog_rtmp.xml`, `res/layout/activity_preview.xml`, `ui/MediaPreviewActivity.kt`.
- Resources: a new `capability_hints.xml` in `values`, `values-de`, `values-es`, `values-ru`, `values-uk` and `values-zh-rCN`. No existing string is edited.
- Tests: a new JVM unit test for the pure capability function under `app/src/test`.
- Ordering: edits symbols that `split-main-activity` moves; see design.md "Dependencies".
- Out of scope: see design.md Non-goals.
