# Design

## Context

Verified in the tree (see proposal.md for motivation):

- `MediaDownloader.run` (net/MediaDownloader.kt:48-68) maps each job to `Result { SAVED, SKIPPED, FAILED }`
  (:44) and reports only `onFileDone(index, done: Boolean)` (:40) and `onComplete(saved, skipped, failed)`
  (:41). The reason for a `FAILED` is only written to the log (e.g. :97, :103, :139, :166, :241).
- Whole files: `downloadOne` (:88-177) streams into a pending MediaStore item and resumes with a patient
  loop (`MAX_RESUMES = 20`, `MAX_BARREN = 5`, 750 ms back-off, :165-175). The long comment at :111-133 records
  measured camera behaviour: 404 and 500 are transient "busy", not "gone". That behaviour must not change.
- `HttpClient.download` (net/HttpClient.kt:106-141) returns only `Fetch { DONE, INTERRUPTED, RANGE_IGNORED,
  FAILED }` (:86-97). Its single `catch (e: Exception)` (:134) covers connect errors, mid-stream read errors
  **and** `out.write` errors (:127), and returns `INTERRUPTED` for all of them. A "No space left on device"
  write therefore looks like a dropped link and is retried with back-off until `MAX_BARREN`. `FAILED` means
  a non-2xx status (:110-112) and carries no code.
- Trimmed export: `downloadTrimmed` (:181-249) wraps everything in `catch (e: Exception)` (:240) that logs and
  returns `FAILED`; no reason reaches the UI.
- Silent or lossy handling on user-facing paths: pending-item open uses `runCatching{}.getOrNull()` (:102,
  :138, :186) and turns a `SecurityException` into "open failed"; on :103 the failure also removes the saved
  pending-Uri preference, orphaning a resumable partial row; the range-ignored truncate (:151) swallows its
  error and continues as if the file were empty; `Thread.sleep` (:175) swallows `InterruptedException` and
  clears the interrupt flag; `markComplete` (:275) and `createPending` (:264) can throw and nothing in `run`
  catches, so the exception escapes the worker `Thread` in MainActivity.kt:2735-2747 (`try/finally`, no
  `catch`) and takes the process down, never calling `onComplete`.
- UI: `onDownloadClicked` (ui/MainActivity.kt:2655-2748) builds the `Progress` listener. `onComplete`
  (:2719-2731) writes `download_done` into `overallText`, clears `fileText` and hides `progressArea` after
  3000 ms. Failed items stay in the queue (`dequeuePaths` only drops done keys), so the Download FAB
  (`updateDownloadFab`, :2230-2243, "Download (n)") is the retry control. `maybeResumeAfterRejoin`
  (:2620-2627) re-enters `onDownloadClicked` after a Wi-Fi rejoin.
- `app/build.gradle` has no `unitTests.returnDefaultValues`, so JVM tests cannot touch `android.*` types
  (e.g. construct `android.system.ErrnoException`). `HttpClient` imports only `java.*` and can be tested
  against a local `com.sun.net.httpserver.HttpServer` (it builds `http://$ip$path`, so `127.0.0.1:<port>` works).

## Goals / Non-Goals

**Goals:**
- One closed reason per failed job, produced by a pure classifier over typed signals, unit-tested on the JVM.
- Reason reaches the user next to the retry control and stays until the next run.
- Hopeless local retries end immediately; patient retries for link drops and busy camera are unchanged.
- No silent swallowing on user-facing paths; cleanup stays quiet. No failure leaves the run without a report.

**Non-Goals:**
- No cancel button, free-space pre-check, notification, per-file failure screen, or new retry policy.
- No change to HTTP requests (URLs, headers, Range semantics, `Connection: close`), timeouts, back-off
  constants, `MAX_RESUMES`/`MAX_BARREN`, trim algorithm, or any DUML traffic.
- `Action6PhotoImporter` and the Action 6 auto-import toast are untouched.

## Decisions

### D1. Pure classifier in a new file `net/DownloadFailure.kt`
```
enum class DownloadFailureReason { CONNECTION_LOST, STORAGE_FULL, PERMISSION_DENIED, CAMERA_BUSY,
                                   UNSUPPORTED, CANCELLED, UNKNOWN }
val DownloadFailureReason.endsJobImmediately  // STORAGE_FULL, PERMISSION_DENIED, UNSUPPORTED, CANCELLED
data class DownloadFailure(val reason: DownloadFailureReason, val detail: String)  // detail: log only
enum class FailureStage { FETCH, SINK_WRITE, GALLERY, TRIM, OTHER }
fun classifyDownloadFailure(stage: FailureStage, cause: Throwable?, httpStatus: Int? = null,
                            cameraReachable: Boolean? = null): DownloadFailureReason
```
Rules, first match wins, inspecting the whole `cause` chain:
1. `InterruptedException`, `java.util.concurrent.CancellationException` or `ClosedByInterruptException`
   → CANCELLED. **`SocketTimeoutException` is an `InterruptedIOException` and MUST NOT match** (it is a link
   failure), so match exact types, not `InterruptedIOException`.
2. `SecurityException`, or a message containing `EACCES`/`EPERM`/`Permission denied` → PERMISSION_DENIED.
3. A message containing `ENOSPC`, `No space left`, `EDQUOT` or `Disk quota` → STORAGE_FULL. Matching is by
   message because `android.system.ErrnoException` (whose message carries the errno name) cannot be built in
   JVM tests.
4. Stage FETCH: `httpStatus` 404 or >= 500 → CAMERA_BUSY (matches the measured firmware behaviour); any other
   non-2xx → UNSUPPORTED; otherwise any `IOException` (socket, timeout, connect, EOF, "unexpected end of
   stream", network unreachable) → CONNECTION_LOST.
5. Stage TRIM: `IllegalArgumentException`/`IllegalStateException` (muxer rejects a track or state) →
   UNSUPPORTED; an `IOException` from the extractor is ambiguous (native message), so use `cameraReachable`:
   `false` → CONNECTION_LOST, `true` → UNSUPPORTED, `null` → UNKNOWN.
6. Stage SINK_WRITE or GALLERY with no storage/permission match → UNKNOWN (never CONNECTION_LOST: the link
   did not fail).
7. Otherwise UNKNOWN.

Explicit non-exception UNSUPPORTED sources are produced by the caller, not guessed: invalid trim range
(:182) and no audio/video tracks (:207).

*Alternatives:* a sealed hierarchy of exception types thrown from `HttpClient` (rejected: forces `Fetch`
callers to change and still needs message sniffing for ENOSPC); reading `ErrnoException.errno` (rejected: not
JVM-testable).

### D2. `HttpClient` reports why, with identical wire behaviour
Add `class FetchResult(val fetch: Fetch, val httpStatus: Int? = null, val cause: Throwable? = null,
val sinkFailed: Boolean = false)` and `fun downloadDetailed(...)`: FetchResult` holding the current body of
`download`. `download(...)` becomes `downloadDetailed(...).fetch`, so `Action6PhotoImporter.kt:75` and the
`Fetch` enum are unchanged. In `downloadDetailed`:
- non-2xx: `FetchResult(FAILED, httpStatus = code)`; Range ignored: `RANGE_IGNORED`.
- `out` is wrapped in a private `FilterOutputStream` that rethrows `IOException` from `write`/`flush` as a
  private `SinkWriteException(cause)`; the existing `catch` returns `FetchResult(INTERRUPTED, cause = e.cause
  or e, sinkFailed = e is SinkWriteException)`. Requests, headers, buffer size, `runCatching { out.flush() }`
  (quiet cleanup) and `Connection: close` do not change.

*Alternative:* a new `Fetch.WRITE_FAILED` value (rejected: every `==` comparison and the Action 6 importer
would need auditing).

### D3. Downloader flow
- `Result` becomes a private sealed type: `Saved`, `Skipped`, `Failed(DownloadFailure)`.
- `Progress.onFileDone(index, done, failure: DownloadFailure?)` (non-null iff `!done`). `onComplete` is
  unchanged; the only implementer is the anonymous listener at MainActivity.kt:2679.
- `downloadOne` keeps the loop and constants. It records the last attempt's `FetchResult`; when it ends
  (`barren >= MAX_BARREN || attempt >= MAX_RESUMES`, :165) the reason comes from classifying that last
  result (stage FETCH). When `sinkFailed`, classify with stage SINK_WRITE; if the reason
  `endsJobImmediately`, return `Failed` straight away with no back-off and no further camera request. The
  partial pending item and its `dl_<path>` preference are left untouched, so the next Download resumes.
- Pending-item opens (:102, :138, :186) go through one helper that returns the descriptor or throws; callers
  classify (stage GALLERY). The preference is dropped (today's recovery: fresh item next time) **only when the
  row is confirmed missing**: the open failed and a `ContentResolver.query` of that Uri returns no row. A
  `FileNotFoundException` alone is not proof, because the platform reports `EACCES` and similar errors as
  `FileNotFoundException`; classification runs first and a PERMISSION_DENIED / STORAGE_FULL result keeps the
  preference, as does any failure where the row still exists. (Today :103 removes it on every failure.)
- Range-ignored truncate (:151): failure is a job failure classified at stage SINK_WRITE (a swallowed failure
  would resume at a stale offset and splice corrupt bytes).
- `Thread.sleep` (:175): on `InterruptedException`, restore the interrupt flag and return
  `Failed(CANCELLED)`; `run` stops starting jobs after a CANCELLED result (remaining jobs stay queued,
  not counted failed). There is no cancel UI, so CANCELLED is reachable only by thread interruption; it is
  kept because the interrupt is today silently lost and the reason is part of the contract.
- `run` wraps each job in `try/catch (e: Exception)` and converts it to `Failed(classify(OTHER, e))`, so
  one bad job cannot skip `onComplete` or crash the worker thread (`createPending`, `markComplete`).
- `downloadTrimmed`: `catch (e: Exception)` (:240) probes reachability **only on failure and only for an
  `IOException`** with the existing `http.headCode(path) > 0` call (the same kind of HEAD `estimateBytes`
  already issues at :73), then classifies at stage TRIM. The pending item is still deleted (quiet
  cleanup).
- Quiet by design (comment each): `runCatching` at :92 (stale preference parse), :94 (stale-item probe falls
  through to a fresh item), :145 (flush/close after bytes already persisted, `statSize` is authoritative), the
  `delete`/`release`/`close` cleanup at :187, :242, :245-247, `HttpClient`'s `runCatching { out.flush() }`.
  `downloadedUri` (:343) returns null on a failed query; it has no logger and feeds badges, so it is left.

### D4. UI
In the `Progress` listener (MainActivity.kt:2679-2735), `onFileStart` stores the display name,
`onFileDone` collects `(name, reason)` for failures and logs each as `fail <name>: <REASON> (<detail>)`.
`onComplete` keeps the `download_done` counts in `overallText`; when failures exist it sets `fileText` to
`download_failure_line(name, reasonText)` of the first failure plus `download_failure_more(n-1)` when
n > 1, and **skips** the 3000 ms hide. The next run's `onStart`/`onFileStart` already rewrite `overallText`
and `fileText` (:2688-2704), which is what clears the failure. Because `progressArea` reserves fixed space so the grid does not
jump (activity_main.xml:188-221), `fileText` gets `maxLines="2"` with end ellipsize; the full text is in the
log. When a Wi-Fi rejoin auto-resumes (`maybeResumeAfterRejoin`), the new run's `onStart` replaces the text.

Strings (values/strings.xml near `download_done`; translations in values-de, -es, -uk, -zh-rCN `strings.xml`
and values-ru `additional_ui.xml`, wherever `download_done` lives per locale): `download_failure_line`
(`%1$s — %2$s`), `download_failure_more` (`+%1$d more`), and one self-contained sentence with the retry
hint per reason: `download_reason_connection_lost`, `_storage_full`, `_permission_denied`, `_camera_busy`,
`_unsupported`, `_cancelled`, `_unknown`. A pure `reasonStringRes(reason)` mapping lives next to the UI code
(not in the classifier, which must stay Android-free); a JVM test cannot resolve resources, so completeness is
checked by lint (`MissingTranslation`) and a test that every enum value has a mapping entry.

## Risks / Trade-offs

- [ENOSPC detected by message text] → Covered by exact-type and message tests; unrecognised errors fall to
  UNKNOWN rather than a wrong specific reason, and the exception type is logged.
- [Ending storage-full/permission jobs early changes retry count] → Only affects failures that can never
  succeed by waiting; the partial item and queue entry survive, so the user's next Download resumes.
- [PERMISSION_DENIED is rare: API 29+ apps write their own MediaStore items without a runtime permission]
  → Kept for revoked scoped access, managed profiles and vendor ROM quirks; cheap to classify.
- [Keeping the preference on non-"missing" open failures could leave an unusable row] → The next run
  re-probes it (:94); if the row is then confirmed missing, the preference is dropped as today.
- [Failure text can wrap and shift the grid] → `maxLines`/ellipsize on `fileText`.
- [Conflicting strings.xml edits with other polish changes] → Append one clearly delimited block per file.
- [MediaDownloader.run itself needs a `Context`] → Logic that matters (classification, terminal rule, sink
  wrapper) is in context-free code; the end-to-end flow is in Manual device checks.

## Dependencies

- Must land after `split-main-activity`: edits only the download `Progress` listener inside
  `onDownloadClicked` (and the views `overallText`, `fileText`, `progressArea`) in `ui/MainActivity.kt`. If
  that refactor moves the download code, apply the same edit at its new location.
- Does not touch `CameraSession.kt`; independent of `split-camera-session`.
- `net/HttpClient.kt` keeps `download()` with its signature, so `improve-action6-import-feedback`
  (Action6PhotoImporter) is unaffected; if it also edits `HttpClient.kt`, the integrator merges the additive
  `downloadDetailed`.
- Appends string blocks to `values*/strings.xml` and `additional_ui.xml` (ru) and one attribute to
  `res/layout/activity_main.xml`; may textually conflict with other changes editing those files.

## Open Questions

- Whether the failure line should survive a process restart (assumed no: it is run-scoped UI state).
