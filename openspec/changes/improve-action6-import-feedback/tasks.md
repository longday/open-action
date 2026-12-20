# Tasks

## 1. Outcome model and classification (pure logic)

- [ ] 1.1 In `net/Action6ImportCore.kt` add `Action6FailureReason` (order STORAGE_FULL, PERMISSION, STORAGE, NETWORK, UNSUPPORTED), `Action6FileOutcome`, and `Action6ImportResult` with derived saved/duplicates/failed counts. Verify with `Action6ImportCoreTest`: a mixed result yields the right counts and every failed outcome has a reason.
- [ ] 1.2 Add `classifyAction6Error(Throwable)`: SecurityException (also as a cause) is PERMISSION, ENOSPC / "No space left on device" anywhere in the cause chain is STORAGE_FULL, anything else is STORAGE. Verify with tests for each class, a wrapped SecurityException, an ENOSPC-bearing cause, and an unrelated `IOException`.
- [ ] 1.3 Add `SinkCapture` (records and rethrows the first write/flush/close `IOException`, bulk `write` override) and `classifyAction6Fetch(fetch, sinkError, jpegComplete)`. Verify with tests: sink error beats INTERRUPTED (storage full, not network), FAILED/INTERRUPTED/RANGE_IGNORED map to NETWORK, DONE with an incomplete body (HTML, missing end marker) maps to UNSUPPORTED, DONE with a complete JPEG yields no reason, and bytes passed through `SinkCapture` + `JpegOutput` stay identical.
- [ ] 1.4 Add `summarizeAction6Import(result)` with fixed reason priority and at most 3 example names per reason, and `action6OutcomeLogLine(outcome)`. Verify with tests: network + storage-full in either order lists storage full first, ten failures of one reason give count 10 and 3 examples, a duplicates-and-saves-only result has no groups, the log line contains the file name, reason and exception class name and a duplicate line contains no reason.

## 2. Importer

- [ ] 2.1 Rework `Action6PhotoImporter.run`/`copy` to return `Action6ImportResult`: one outcome per JPG/JPEG file (non-JPEG still ignored), `copy` returns Saved/Cancelled/Failed(reason, error), `SinkCapture` wraps the MediaStore stream, and `catch (_: Exception)` is replaced by `classifyAction6Error`. Verify by code inspection against the spec scenarios and `:app:compileDebugKotlin` via `bash tools/build-debug.sh`.
- [ ] 2.2 Treat a closed session (inactive before, during or after a download, or an exception while inactive) as Cancelled: stop the loop, set `interrupted`, add no outcome for that file, still delete the pending MediaStore row. Verify by code inspection that no failed outcome is created on that path.
- [ ] 2.3 Add a `log: (String) -> Unit` constructor parameter; log one line per non-saved outcome and one run-summary line, never the `camera` argument. Verify by code inspection: `camera` is only used for `action6PhotoIdentity`.
- [ ] 2.4 Confirm the ledger is written only for saved and duplicate outcomes. Verify by code inspection.

## 3. UI hook and strings

- [ ] 3.1 Add `ui/Action6ImportSummary.kt` with `showAction6ImportSummary(activity, summary)` building the `AlertDialog` (counts line, one paragraph per reason with count and hint, optional "e.g." example names, OK button) and guarded by `isFinishing || isDestroyed`. Verify with lint and `assembleDebug`.
- [ ] 3.2 In `MainActivity.autoImportAction6Photos` pass `::logLine` to the importer, replace the ad hoc log line with the summary line, keep the toast for no-failure runs, call `showAction6ImportSummary` for runs with failures, and skip both for interrupted or stale runs (`generation != datalinkGen.get()`). Verify by code inspection that no other part of `MainActivity.kt` changed.
- [ ] 3.3 Add the new strings (dialog title, one hint per reason with a `%1$d` count, example line) to `values/strings.xml` and translate them in `values-de`, `values-es`, `values-uk`, `values-zh-rCN` and (in `additional_ui.xml`) `values-ru`, without `tools:ignore="MissingTranslation"`. Verify `:app:lintDebug` reports no MissingTranslation for them.

## 4. Verification

- [ ] 4.1 Run `bash tools/build-debug.sh` (unit tests, lint, assemble) and confirm it passes.

## Manual device checks

- With a camera: import a batch, then drop the camera Wi-Fi mid-run; confirm the dialog reports the network reason with its hint and that reopening Offload retries only the missed photos.
- Fill phone storage (or use a small emulator volume) and import; confirm the storage-full reason is shown and that the log line carries the storage-full reason.
- Leave the camera session (disconnect) during an import; confirm no failure dialog appears and the log shows an interrupted run.
- Run a full successful import; confirm only the short toast appears.
- Enable "Save logs", run an import with a failure, and confirm the per-file line and summary line are in the log file and contain no camera address.
- Check the dialog text in each of the six locales for truncation.
