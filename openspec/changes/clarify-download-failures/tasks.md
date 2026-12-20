# Tasks

Prerequisite: `split-main-activity` has landed (see design.md "Dependencies"). Run JVM tests with
`./gradlew :app:testDebugUnitTest --tests '*net.*'` and the full check with `bash tools/build-debug.sh`.

## 1. Failure model and classifier

- [x] 1.1 Add `net/DownloadFailure.kt` with `DownloadFailureReason`, `endsJobImmediately`, `DownloadFailure`, `FailureStage` and `classifyDownloadFailure` per design D1; verify it compiles with no `android.*` imports (code inspection).
- [x] 1.2 Add `app/src/test/java/dev/konraditurbe/osmosis/net/DownloadFailureTest.kt` covering: ENOSPC / "No space left on device" / EDQUOT in a nested cause chain → STORAGE_FULL; `SecurityException` and "EACCES" → PERMISSION_DENIED; FETCH with status 404, 500, 503 → CAMERA_BUSY; 403/400 → UNSUPPORTED; `SocketException`, `SocketTimeoutException`, `EOFException`, "unexpected end of stream" → CONNECTION_LOST; `SocketTimeoutException` is NOT CANCELLED while `InterruptedException`, `CancellationException`, `ClosedByInterruptException` are; TRIM `IllegalStateException` → UNSUPPORTED; TRIM `IOException` → CONNECTION_LOST / UNSUPPORTED / UNKNOWN for reachable false / true / null; SINK_WRITE `IOException("Input/output error")` → UNKNOWN (not CONNECTION_LOST); unmatched exception → UNKNOWN; `endsJobImmediately` true exactly for STORAGE_FULL, PERMISSION_DENIED, UNSUPPORTED, CANCELLED. Verify with `--tests '*DownloadFailureTest'`.

## 2. HttpClient reports why

- [x] 2.1 Add `FetchResult` and `downloadDetailed` to `net/HttpClient.kt`, make `download` delegate to it, and wrap the sink so write/flush `IOException`s become a private `SinkWriteException` (design D2); verify `Action6PhotoImporter.kt` compiles unchanged and the request code (URL, headers, `Connection: close`, buffer size, timeouts) is byte-for-byte the same by diff inspection.
- [x] 2.2 Add `net/HttpClientDownloadTest.kt` using a one-shot `ServerSocket` (AGP excludes `jdk.httpserver` from the test compile classpath) on `127.0.0.1:<ephemeral>` (client built with `HttpClient("127.0.0.1:<port>")`): 200 full body → `DONE`; ranged request answered 200 → `RANGE_IGNORED`; 206 with remainder → `DONE` and progress totals start at the range offset; status 500 and 404 → `FAILED` with that `httpStatus`; server closing mid-body → `INTERRUPTED` with `sinkFailed == false` and the received bytes retained; an `OutputStream` throwing `IOException("No space left on device")` → `INTERRUPTED` with `sinkFailed == true` and the cause preserved; connection refused → `INTERRUPTED`, not an exception. Verify with `--tests '*HttpClientDownloadTest'`.

## 3. MediaDownloader reporting and stopping rules

- [x] 3.1 Change `Result` to a sealed type with `Failed(DownloadFailure)`, extend `Progress.onFileDone` with `failure`, and wrap each job in `run` with a per-job `try/catch` that classifies unexpected exceptions (design D3); verify by inspection that `onComplete` is reached when a job throws and that `failed` counts such jobs.
- [x] 3.2 In `downloadOne`: classify the final attempt's `FetchResult` when the barren/`MAX_RESUMES` limit ends the job; return immediately (no back-off, no further request) when a sink failure classifies as an `endsJobImmediately` reason; keep `MAX_RESUMES`, `MAX_BARREN`, `RESUME_BACKOFF_MS`, the offset/`statSize` logic and the pending-item preference intact for resumable reasons. Verify the 404/500-is-busy comment block still holds and the loop diff shows no constant or timing change.
- [x] 3.3 In `downloadOne`: replace `runCatching{openFileDescriptor}` (initial open, reopen) with a helper that throws, classify at stage GALLERY, drop the saved preference only when the row is confirmed missing (open failed AND a query of the Uri returns no row; a `FileNotFoundException` or an EACCES-wrapping one with the row present keeps it); make a failed range-ignored truncate a classified job failure; turn `InterruptedException` from the back-off sleep into `Failed(CANCELLED)` with the interrupt flag restored, and make `run` stop starting jobs after a CANCELLED result. Verify by inspection that no user-facing `runCatching` remains in these paths and that the cleanup ones listed in design D3 are the only ones left, each with a one-line comment.
- [x] 3.4 In `downloadTrimmed`: return UNSUPPORTED for an invalid range and for "no A/V tracks"; classify the caught exception at stage TRIM, probing `http.headCode(path)` only for an `IOException`; keep best-effort `delete`/`release`/`close` quiet and ensure a failing cleanup call cannot replace the job's reason. Verify the stream-copy algorithm lines are unchanged by diff inspection.

- [x] 3.5 Add a unit-testable decision for the resume-key rule (a pure function taking the classified reason and a row-exists flag, in `DownloadFailure.kt`) and test it in `DownloadFailureTest`: missing row drops the key; permission-denied, storage-full or existing row keeps it. Verify with `--tests '*DownloadFailureTest'`.

## 4. UI, strings and layout

- [x] 4.1 Add the failure strings (`download_failure_line`, `download_failure_more`, `download_reason_*` for all seven reasons) to `values/strings.xml` and translations to `values-de`, `values-es`, `values-uk`, `values-zh-rCN` (`strings.xml`) and `values-ru` (`additional_ui.xml`), next to each locale's `download_done`; run `./gradlew :app:lintDebug` and verify no `MissingTranslation` or `StringFormatCount` findings for these keys.
- [x] 4.2 Update the `Progress` listener in `onDownloadClicked` to collect `(name, reason)` per failed file, log each failure with its detail, render the first failure plus a "+N more" count in `fileText` after `onComplete`, and skip the 3 s hide when failures exist; set `maxLines="2"` with ellipsize on `fileText` in `activity_main.xml`. Add a `reasonStringRes` mapping and a JVM test asserting every `DownloadFailureReason` has an entry. Verify by `:app:testDebugUnitTest` and by inspection that a fully successful run still hides after 3 s.

## 5. Integration

- [x] 5.1 Run `bash tools/build-debug.sh` (unit tests, lint, assemble) and verify it passes with no new lint warnings.

## Manual device checks

Cannot be run by agents; the user verifies with the CI APK.

- Fill phone storage nearly full, download a large clip: run ends quickly with the storage-full message next to Download; free space, tap Download: transfer resumes from the stored length (no restart from 0).
- Switch the camera's Wi-Fi off mid-download: connection-lost message appears (or the auto-resume after rejoin completes the file without a lasting error).
- Hammer the camera (second client) while downloading: busy message after the patient retries, not after the first refusal; a later Download finishes the file.
- Export a trimmed clip from a file whose container has no usable tracks (or an unsupported codec): unsupported message, no leftover pending item in the gallery.
- Queue three files, make the second fail: first and third save, failure line names the second file, queue still shows "Download (1)".
- Confirm the failure line stays until the next Download tap and that a clean run still hides its progress after about 3 seconds.
- Spot-check the new messages in German, Spanish, Russian, Ukrainian and Simplified Chinese for truncation.
