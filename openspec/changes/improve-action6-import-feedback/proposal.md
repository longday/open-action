# Proposal: Improve Action 6 import feedback

## Why

The Action 6 JPG auto-import reduces every problem to one bare "N failed" toast shown for a couple of seconds. The user cannot tell whether to move closer to the camera, free phone storage, or give up on a file, and the log records no reason either. The reason is already known at the point of failure and is simply thrown away.

## What Changes

- Record a per-file outcome during an import run: saved, duplicate (already imported) or failed with a reason: network, storage full, storage error, permission, or unsupported content.
- Keep the existing saved/duplicate/failed counts and add a per-reason breakdown to the run result.
- When a run had failures, show the user a summary dialog that lists each reason with its file count and one actionable hint. A run without failures keeps today's short toast.
- Stop counting a run that was cut short (camera session closed, user left) as a failure; report it as interrupted and do not show a failure dialog for it.
- Log one line per non-saved file and a run summary through the shared file log, with the reason and the exception type. Never log the camera address or coordinates.
- Classification and summary building are pure functions covered by JVM unit tests (extending `Action6ImportCoreTest`).
- Add the new user-facing strings in English plus de, es, ru, uk and zh-rCN.

Non-goals: new import features (non-JPEG formats, videos, manual retry button, background or scheduled import, settings for the target folder), changes to camera HTTP/protocol behavior, changes to `HttpClient`, and persisting failure history across runs.

## Capabilities

### New Capabilities
- `action6-photo-import`: Action 6 JPG auto-import outcome reporting: per-file failure reasons, the run summary shown to the user, and the diagnostic log.

### Modified Capabilities

None (no spec exists yet under `openspec/specs/`).

## Impact

- `app/src/main/java/dev/konraditurbe/osmosis/net/Action6ImportCore.kt`: new outcome and reason types, failure classifier, summary builder, write-failure-capturing output stream.
- `app/src/main/java/dev/konraditurbe/osmosis/net/Action6PhotoImporter.kt`: record outcomes instead of counters; take a logging callback.
- `app/src/main/java/dev/konraditurbe/osmosis/ui/MainActivity.kt`: `autoImportAction6Photos` only (result handling and the summary dialog).
- `app/src/main/res/values*/strings.xml` and `values-ru/additional_ui.xml`: new strings with translations.
- `app/src/test/java/dev/konraditurbe/osmosis/net/Action6ImportCoreTest.kt`: new scenarios.
- No camera protocol, command or timing changes.
