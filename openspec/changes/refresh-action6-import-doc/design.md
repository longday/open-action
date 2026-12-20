# Design: Refresh the Action 6 import document

## Context

Documentation-only change. Line numbers are for the base commit of this branch and name the code each documented statement is checked against.

- `ACTION6-AUTO-IMPORT.md` (24 lines) is written as a patch note for upstream Osmosis: base commit `0de3bfc`, a `git apply` build recipe, a "cloud build attempt" note and "This is not a production APK". `README.md` (27 lines) links it as "the import test plan" (last paragraph) and summarizes the importer under "Current prototype". `OSMOSIS-UPSTREAM.md` is the upstream README and is out of scope.
- Setting: a `CheckBox` on the camera selection screen (`res/layout/activity_main.xml:78-82`, label `action6_auto_import`, English "Import Action 6 JPGs automatically on Offload"), persisted in the `action6_auto_import` preferences under `enabled`, default false (`ui/MainActivity.kt:740-745`).
- Trigger: the only call site is `autoImportAction6Photos(fixed, gen)` after the first manifest snapshot, guarded by `reached` (`MainActivity.kt:2038`). `loadMorePages()` (`MainActivity.kt:2382-2401`), which appends older pages when the user scrolls (or auto-pages), never calls the importer. The manifest is logged as the newest page (`CameraSession.kt:367`, "newest page"; pagination comments at `CameraSession.kt:119-148`).
- Gating inside `autoImportAction6Photos` (`MainActivity.kt:2629-2635`): a camera address must be known, `currentModelId == 0x0018` and brand DJI (the Action 6 only), `downloadRunning` must be false, the preference must be on, and at least one JPG/JPEG must exist in the file list. The run holds `downloadRunning = true` for its duration (`MainActivity.kt:2637`, cleared at 2653), so the Download button shows its running state and is disabled (`updateDownloadFab`, `MainActivity.kt:2230-2243`).
- Copy (`net/Action6PhotoImporter.kt`): extension filter JPG/JPEG, case-insensitive through `CameraFile.ext` (`Action6PhotoImporter.kt:29`, `core/CameraFile.kt:134`); destination `Pictures/Action6/` via `MediaStore.Images` with `IS_PENDING` (lines 20, 60-64, 79); file name `<camera name without extension>_<first 12 hex of the identity>.jpg` (line 31); identity is SHA-256 over upper-cased camera address, storage index and path (`net/Action6ImportCore.kt:7-10`); skip when the ledger or MediaStore already has it (lines 33-35); the ledger is written for skipped and saved only (lines 34, 38); a body is published only if it starts with the JPEG start marker and ends with the end marker (`JpegOutput`, `Action6ImportCore.kt:13-34`, used at `Action6PhotoImporter.kt:71`); a failed or partial entry is deleted (lines 83-85); the transfer aborts when the session generation changes (line 73).
- "Camera address" is the BLE device address (`MainActivity.kt:1591`), so the ledger is per phone-visible camera, storage and path, not per photo content.
- Reporting today: counts toast `action6_auto_import_done` (`MainActivity.kt:2646`); failures are one number with no reason (`Action6PhotoImporter.kt:41,44`). `improve-action6-import-feedback` replaces this with a per-reason dialog and an interrupted state.
- Build: `tools/build-debug.sh` runs unit tests, lint and `assembleDebug`, requiring JDK 21, `platforms;android-36` and `build-tools;35.0.0`; the README already describes the debug APK and the `open-action-debug` CI artifact.

## Goals / Non-Goals

**Goals:**
- The guide's every behavioral statement is true of the code at the commit it ships with, and a reader can falsify each one with a test step.
- One source of truth per fact: README gives the short version and the limits in the same words; the guide gives detail.
- The test plan is usable by someone who has only a camera, a phone and the debug APK.

**Non-Goals:**
- Any code, string or manifest change; changing behavior to remove a documented limit.
- Documenting unverified behavior as fact: anything not derivable from code or a recorded device result is labeled "to be confirmed".
- Restructuring README beyond the importer paragraph and link text.

## Decisions

### D1. Keep the file name, retitle and restructure
Keep `ACTION6-AUTO-IMPORT.md` (README links it; renaming would be pure churn). New outline: (1) what it does, (2) turn it on, (3) what is and is not imported (limits), (4) where files go and how duplicates/retries work, (5) failure reporting, (6) Google Photos, (7) build, (8) device test plan, (9) status. Alternative: split into a user guide and a separate test-plan file. Rejected: the README already refers to one file, and the plan is short.

### D2. Limits come from code, each cited in the task that writes them
The limits section is built from the Context bullets above rather than from the old prototype-scope sentence. In particular it says:
- newest catalogue page only, because the importer is invoked once from the manifest handler and never from `loadMorePages` (the page size is camera-determined; the pagination comment mentions a grid stopping at 45 files on one store, so the guide says "the first page the camera returns" and does not promise a number);
- Action 6 only and not while another transfer runs;
- JPG/JPEG only, so DNG, other photo formats and video are left to the normal Download queue;
- started only through Offload: a run begins when the user opens a camera in the app; there is no Bluetooth discovery or screen-locked connection. Pausing the app does not itself stop a copy (`onPause` at `MainActivity.kt:896-901` only clears the resumed flag; the importer checks the session generation at `MainActivity.kt:2642`, which `onDestroy` (`MainActivity.kt:903-905`) and a new connect change), so the guide does not claim "foreground only" and says instead that leaving the camera session or closing the app interrupts a run. The next attempt for a failed file is the next time Offload is opened, only while it is still on the first page, and never in the background.
- no run starts when the first list has no JPG/JPEG (`MainActivity.kt:2634-2635`).
Alternative: soften to "prototype limitations" without specifics. Rejected: the specifics are exactly what the user lacked.

### D3. Duplicate identity caveat is documented as a risk, not fixed
The identity uses camera path, so a formatted card whose numbering restarts could reuse a path and be skipped as already imported (the 12-hex name suffix and the ledger both derive from it). This is derived from code; whether Action 6 actually reuses paths after formatting is [INFERENCE], so the guide states the code fact and gives a test step to confirm, with the expected result recorded after the device check. Changing the identity is a behavior change and is out of scope.

### D4. Failure-reporting wording is conditional on the feedback change
The section is written for the post-`improve-action6-import-feedback` state: failures show a summary with per-reason counts and hints (storage full, permission, storage, network, unsupported), a clean run shows the short count toast, an interrupted run reports nothing as failed, failed photos stay un-imported and are retried the next time Offload opens. If this change is applied before that one, write only the count toast and the retry fact, and add the rest when it lands (the spec scenario "No claim of unshipped behavior" enforces this). Alternative: document the target state now. Rejected: the guide would be false at the commit that carries it.

### D5. Test plan shape
A numbered table: step, action, expected result. Fixed set, matching the spec: first import (count toast, files in `Pictures/Action6` with the suffix, EXIF intact, originals still on the card); repeat (all "already saved", nothing new); one new photo (only it is added); mixed card with DNG and video (neither copied); more photos than the first page (older ones not imported; scrolling does not start an import); both storage types (SD and internal each); formatted-card path reuse (D3); Wi-Fi drop mid-import (network reason, retry on next open, no partial file left); low phone storage (storage-full reason); leaving the session mid-import (no failure report); Google Photos backup of the `Action6` folder (photo appears in Photos; no Google sign-in inside the app); non-Action-6 DJI camera (nothing is imported). Steps 1-2 and 9-12 are device-only; the guide marks them so. Status line at the end says "not yet verified on hardware" until someone records otherwise; recording results is a future edit, not part of this change.

### D6. README edit is minimal
Only the "Current prototype" paragraph and the last paragraph's link text change. The paragraph gains the first-catalogue-page, JPG-only and Offload-started scope in the guide's words and keeps the existing "does not yet discover ... with the phone locked" sentence. Link text becomes "the Action 6 import guide and test plan".

## Dependencies

- `improve-action6-import-feedback` (preferred to land first): changes what the failure-reporting section may say (D4). It touches `net/Action6PhotoImporter.kt`, `net/Action6ImportCore.kt`, `MainActivity.autoImportAction6Photos`, strings, and `Action6ImportCoreTest`; this change touches none of them.
- This change touches no `MainActivity.kt` or `CameraSession.kt` symbols, so `split-main-activity` and `split-camera-session` do not affect it. Line citations above go stale after those refactors; the guide itself carries no code references, so it does not.
- Files owned by this change at implementation time: `ACTION6-AUTO-IMPORT.md`, `README.md`. No other change edits them (checked against the sibling change directories).

## Risks / Trade-offs

- [Guide drifts from code again] → statements are in user terms with no class or line references, and the feedback and any future import change must list the guide among files they touch; noted as a task for reviewers, not enforced by tooling.
- [Hardware claims] → the status section states what was and was not tested; no result is invented.
- [Doc written before feedback change ships] → handled by D4's conditional wording and by ordering in the integrator's plan.
- [Path-reuse caveat may be wrong] → worded as to-be-confirmed with a test step (D3).

## Migration Plan

No data or build migration. Rollback is a plain revert of two Markdown files.

## Open Questions

- Has the importer been run on a real Action 6 since the prototype note was written? The existing text says no hardware test; the rewrite keeps "not yet verified on hardware" unless the integrator supplies results.
- The English label of the setting is quoted in the guide; if the localization change ever renames it, update the quote (it does not today).
