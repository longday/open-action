# Proposal

## Why

When a download or trimmed export fails, the user sees only "Done: N saved, M skipped, K failed" and a
Download button that still says "Download (K)". Nothing says whether the camera dropped the link, the phone
is out of space, the gallery refused the write, or the clip simply cannot be trimmed. Several of those need
different fixes (move closer, free space, grant access), so retrying blindly wastes time. A storage-full
write is currently even mistaken for a dropped link and retried 20 times, and a few user-facing failures are
swallowed by `runCatching` or escape the worker thread entirely.

## What Changes

- Introduce a closed set of download failure reasons: connection lost, storage full, permission denied,
  camera busy, unsupported, cancelled, plus an explicit unknown fallback.
- Classify every failure path of whole-file downloads and trimmed exports into one of those reasons from
  typed signals (HTTP status, which stage failed, exception chain) through a pure, JVM-testable function.
- Report the reason per file and per run through the existing progress callbacks, and show it in the
  download progress area next to the Download (retry) button; the reason stays visible until the next run
  starts instead of vanishing after 3 seconds.
- Stop retrying locally when the reason cannot be fixed by waiting (storage full, permission denied,
  cancelled, unsupported); keep the partial file so the next Download resumes from it.
- Replace silent `runCatching` on user-facing paths (opening the pending item, resume reopen, range-ignored
  truncate, sleep interruption, per-job unexpected exceptions) with classified, logged failures; cleanup
  paths stay quiet.
- Add the new reason strings in English, de, es, ru, uk, zh-rCN.

Non-goals (new features, out of scope): a cancel button, a pre-flight free-space check, automatic retry
policy changes beyond ending hopeless loops sooner, per-file failure list screens, notification-based
failure reporting, changing how the camera is queried or the HTTP request bytes and timing, the Action 6
auto-import path (its own change owns it), and changing trim semantics (still keyframe-aligned stream copy).

## Capabilities

### New Capabilities
- `media-download`: how whole-file downloads and trimmed exports to the gallery report success, skipping,
  resumable partial files, and classified failure reasons to the user.

### Modified Capabilities

(none; `openspec/specs/` has no existing capability for downloads)

## Impact

- Code: `net/MediaDownloader.kt`, `net/HttpClient.kt` (richer result from `download`, same wire behavior),
  new `net/DownloadFailure.kt` (reasons + pure classifier), `ui/MainActivity.kt` (`onDownloadClicked`
  progress listener only), `res/values*/strings.xml` for six locales.
- Tests: new JVM test `app/src/test/java/dev/konraditurbe/osmosis/net/DownloadFailureTest.kt`.
- Dependencies: touches `MainActivity.kt`, so it must land after `split-main-activity`.
