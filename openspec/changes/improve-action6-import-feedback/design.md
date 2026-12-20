# Design: Improve Action 6 import feedback

## Context

Line numbers are for the base commit of this branch.

- `net/Action6PhotoImporter.kt:19-45` loops over files and keeps three integers. Every non-saved path funnels into `failed++`: `copy()` returning false (lines 53-86), any `Exception` swallowed by `catch (_: Exception)` (line 40), and a session that closed after a good download (`!active()`, line 79). The reason exists at each site and is discarded.
- A write error on the MediaStore stream is indistinguishable from a network error today. The sink is wrapped in `JpegOutput` and passed to `HttpClient.download`, whose broad `catch (e: Exception)` turns any `out.write` failure into `Fetch.INTERRUPTED` (`net/HttpClient.kt:106-137`). "Disk full" therefore arrives as a network-looking failure.
- `Fetch` has four values (DONE, INTERRUPTED, RANGE_IGNORED, FAILED; `HttpClient.kt`). The HTTP status is only logged inside `HttpClient`, not returned. This change does not alter `HttpClient`.
- `JpegOutput` (`net/Action6ImportCore.kt:13-34`) already detects "DONE but not a complete JPEG"; that case is currently just `false`.
- Cancellation is signalled by throwing `IOException("Camera session closed")` from the progress callback (`Action6PhotoImporter.kt:72-74`), which `download` also reports as INTERRUPTED, so a closed session is counted as a failure.
- The UI hook is `MainActivity.autoImportAction6Photos` (`ui/MainActivity.kt:2629-2665`). It shows the result through `toast(...)`, a `Toast.LENGTH_SHORT` (line 2646, `toast` at ~2609). The string is `action6_auto_import_done` (`values/strings.xml:228`) with `%1$d imported, %2$d already saved, %3$d failed`. `logLine` (`MainActivity.kt:2960`) writes to logcat and to `FileLog`.
- The call site `MainActivity.kt:2038` only runs when `reached` is true, and the generation guard `generation == datalinkGen.get()` is also the importer's `active()` signal, so an interrupted run is always a stale run from the UI's point of view.
- The app declares no storage permissions. Saving with MediaStore under API 29+ needs none for the app's own entries, so the permission reason is a `SecurityException` from a MediaStore call (for example an entry of the same name owned by another app), not a missing manifest permission.
- `Action6ImportCoreTest` already tests `action6PhotoIdentity` and `JpegOutput` as pure JVM code. The dashboard `tools:ignore="MissingTranslation"` strings are owned by another change; the new strings here are translated and must not use it.

## Goals / Non-Goals

**Goals:**
- Every outcome keeps its reason from the point of failure to the UI and the log.
- Classification, ordering and summary building are pure Kotlin with no Android types, so they run in the JVM unit tests.
- A closed session is no longer reported as a failure.

**Non-Goals:**
- Changing `HttpClient`, `Fetch`, download retry or timing, or any camera request.
- Persisting failure history, a retry button, or suppressing repeats of the same failure across runs.
- Importing anything other than JPG/JPEG, or changing the target folder, naming or ledger format.
- Reworking the `downloadRunning` gating or the manifest-time trigger.

## Decisions

### D1. Outcome model replaces the counters
Add to `Action6ImportCore.kt`:
- `enum Action6FailureReason { STORAGE_FULL, PERMISSION, STORAGE, NETWORK, UNSUPPORTED }`. Declaration order is the display priority (what the user can fix themselves comes first).
- `data class Action6FileOutcome(name, status: SAVED|DUPLICATE|FAILED, reason: Action6FailureReason?, error: String?)`, where `error` is the exception class simple name (never the message, which may carry URIs).
- `Action6ImportResult(outcomes, interrupted)` with derived `saved`, `duplicates`, `failed`.

`Action6PhotoImporter.Result(saved, skipped, failed)` is replaced; `MainActivity` is its only consumer, so the cut over is complete in one change. "Duplicate" is an outcome status, not a failure reason: the user asked for it to be visible, but it needs no action, so it never opens the dialog. Alternative: add DUPLICATE to the reason enum. Rejected because it would force every "any failures?" check to exclude it.

### D2. Distinguish storage errors from network errors with a capturing sink
Add `SinkCapture(out) : FilterOutputStream` placed directly above the MediaStore stream and below `JpegOutput`. It records the first `IOException` from `write`/`flush`/`close` and rethrows it, and overrides the bulk `write(ByteArray,Int,Int)`. After `download` returns, the importer asks `classifyAction6Fetch(fetch, sinkError, jpegComplete)`:
1. a captured sink error wins and is classified by `classifyAction6Error`;
2. otherwise FAILED, INTERRUPTED and RANGE_IGNORED mean NETWORK;
3. DONE with an incomplete JPEG means UNSUPPORTED;
4. DONE with a complete JPEG means success.

Alternatives: pre-check free space before downloading (rejected: size is not known from the manifest entry, races with other apps, and a new `StatFs` path is a feature); change `HttpClient.download` to rethrow sink errors (rejected: shared with the downloader and other in-flight changes, and it alters protocol-adjacent behavior).

A side effect: `SinkCapture` writes in bulk, which removes the byte-at-a-time `FilterOutputStream` default for the underlying stream used today by `JpegOutput` (`Action6ImportCore.kt:30`). This is behavior-neutral for output bytes and is covered by the existing byte-exact test.

### D3. One throwable classifier
`classifyAction6Error(e: Throwable): Action6FailureReason`:
- `SecurityException` anywhere in the cause chain: PERMISSION;
- any cause whose message contains `ENOSPC` or `No space left on device` (case-insensitive): STORAGE_FULL. Android raises `ErrnoException(ENOSPC)` wrapped in `IOException` for this, and matching on the message keeps the function free of `android.system` types so the JVM tests can construct the cases;
- everything else (null `insert()` result, null `openOutputStream`, `update() != 1`, `IllegalStateException`, other `IOException`): STORAGE.

Checked in this order so a wrapped security exception is not mistaken for a space problem. Used for both the sink error and exceptions thrown by `query`/`insert`/`update`, replacing `catch (_: Exception)`.

### D4. Cancellation is its own result, not a failure
`copy()` returns a small sealed result (Saved, Cancelled, Failed(reason, error)) instead of Boolean. `run()` stops at the first Cancelled, sets `interrupted = true`, and does not add an outcome for that file. If an exception is thrown while `active()` is already false it is also treated as cancelled. The partial MediaStore row is still deleted by the existing `finally` (`Action6PhotoImporter.kt:83-85`).

### D5. Summary is pure, dialog is thin
`summarizeAction6Import(result): Action6ImportSummary(saved, duplicates, failed, groups)`, where each group is `(reason, count, examples)`; groups are sorted by the enum order and examples are capped at 3 names in encounter order. The dialog is built in a new `ui/Action6ImportSummary.kt` (`showAction6ImportSummary(activity, summary)`), mapping each reason to a string resource. Keeping the dialog out of `MainActivity.kt` limits the diff there to the result handling inside `autoImportAction6Photos`, which matters for the refactor dependency below. Alternatives: a longer Toast (rejected: no room for reasons and hints, and it disappears while the user is looking at the grid) or a persistent banner in the layout (rejected: new UI surface; polish scope).

No-failure runs keep the existing toast and string. Failure runs show an `AlertDialog` (pattern used widely in `MainActivity`, e.g. `MainActivity.kt:2053-2103`), guarded by `isFinishing || isDestroyed` like the neighbouring dialogs, with the existing counts line as the first line followed by one paragraph per reason. The dialog has a single OK button (`android.R.string.ok`).

### D6. Logging through the existing logger
The importer gets a `log: (String) -> Unit` constructor parameter (mirrors `HttpClient`'s `log`), passed `::logLine` from `MainActivity`, which already forwards to logcat and `FileLog`. A pure `action6OutcomeLogLine(outcome)` formats `name: reason=NETWORK error=IOException` / `name: duplicate`. The run summary line replaces the current ad hoc one at `MainActivity.kt:2643`. The camera address is the importer's `camera` argument and is never passed to the formatter. Alternative: call `FileLog.write` directly from the importer (rejected: skips logcat and couples a `net` class to a global singleton).

### D7. Strings
New strings (English in `values/strings.xml`, translations in de, es, ru, uk, zh-rCN; Russian in `values-ru/additional_ui.xml` next to the existing `action6_auto_import*`): dialog title, one hint per reason with a `%1$d` file count, and an "e.g. %1$s" example line. Phrased without plurals (count after a colon) like the existing `action6_auto_import_done`, so no plurals resources are needed. No `tools:ignore="MissingTranslation"`.

## Dependencies

- `split-main-activity` (refactor, lands first): this change touches `MainActivity.autoImportAction6Photos` (the importer construction, result handling and its `toast`/`logLine` calls) and nothing else in `MainActivity.kt`. If that function moves, apply the same edit at its new location. Symbols used: `datalinkGen`, `downloadRunning`, `main`, `logLine`, `toast`.
- `split-camera-session`: no overlap. `CameraSession.kt` is not touched.
- The localization change (existing dashboard strings only): shares `values*/strings.xml` and `values-ru/additional_ui.xml` as files only; different keys, so only a textual merge is needed.
- Other changes touching `net/` should note that this change does not edit `HttpClient.kt` or `MediaDownloader.kt`.

## Risks / Trade-offs

- [ENOSPC detection by message text could miss a vendor-specific wording] → falls back to the generic STORAGE reason, which still gives a useful hint; the message match is isolated in one function and unit-tested.
- [UNSUPPORTED files are not ledgered, so they are retried and reported on every Offload open] → accepted: persisting a "skip" decision is new state beyond polish; the dialog hint tells the user to download such files manually. Revisit if testers find it noisy.
- [A dialog can interrupt the user in the grid] → it appears only when something failed and needs action; successful runs stay a toast.
- [Failure hints promise a retry on the next Offload open] → true because failures are never ledgered; the importer's ledger write stays on the saved and duplicate paths only (checked by code inspection, since the importer needs Android `ContentResolver` and `SharedPreferences` and is not JVM-testable).

## Migration Plan

No data migration: the ledger keys and the target folder are unchanged. Rollback is a plain revert.

## Open Questions

- Should the dialog offer a "Don't show again" for repeated UNSUPPORTED reports? Deferred until a device shows a camera actually serving non-JPEG bodies for a `.JPG` entry.
- Which exception text the camera/HTTP stack produces for a real full disk on the target Android versions is unverified here; see the manual device checks.
