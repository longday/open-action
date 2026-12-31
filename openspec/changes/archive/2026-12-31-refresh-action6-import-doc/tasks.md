# Tasks

## 1. Rewrite the guide

- [x] 1.1 Confirm `improve-action6-import-feedback` is implemented; if so use its final reason names and hints for the failure section, otherwise write only the count toast and the retry fact (design D4). Verify by comparing the guide text with the strings in `app/src/main/res/values/strings.xml` and `ui/MainActivity.kt` `autoImportAction6Photos` at the commit the doc ships with.
- [x] 1.2 Rewrite `ACTION6-AUTO-IMPORT.md` sections 1-4 and 6 (what it does, turn it on, limits, destination/duplicates/retries, Google Photos) in user terms using the facts in design Context. Verify: `grep -nE "git (clone|checkout|apply)|patch|not a production APK|Cloud build" ACTION6-AUTO-IMPORT.md` returns nothing; the quoted setting label equals `action6_auto_import` in `values/strings.xml`; the limits section names first catalogue page, JPG/JPEG only, Action 6 only, started only through Offload (not "foreground only"), retry only while on the first page, `Pictures/Action6`.
- [x] 1.3 Write the failure-reporting section (design D4) and the path-reuse caveat (design D3, worded to be confirmed). Verify by code inspection against `net/Action6PhotoImporter.kt` that every described outcome has a code path and that no reason or dialog is mentioned if the feedback change is absent.
- [x] 1.4 Write the build section: prerequisites, `bash tools/build-debug.sh`, debug-signed APK path, `open-action-debug` CI artifact, no release. Verify each fact against `tools/build-debug.sh` and the README Build section (same command, same SDK package names).
- [x] 1.5 Write the numbered device test plan (design D5) as a step / action / expected-result table with the device-only steps marked, and a closing status line saying hardware verification is pending. Verify that every requirement scenario in `specs/action6-import-docs/spec.md` has a matching step or sentence (walk the spec list against the document).

## 2. Align the README

- [x] 2.1 Edit the "Current prototype" paragraph of `README.md` to add the first-catalogue-page, JPG-only, Action 6 only and Offload-started scope in the guide's wording, and change the link text to "the Action 6 import guide and test plan". Verify: the link target `ACTION6-AUTO-IMPORT.md` exists, and no README sentence contradicts a limit in the guide (read both side by side).
- [x] 2.2 Check relative links in both files resolve (`EASY-ACTION-PARITY.md`, `OSMOSIS-UPSTREAM.md`, `LICENSE.txt`, `tools/build-debug.sh`). Verify with `ls` on each target.

## 3. Final check

- [x] 3.1 Run `openspec validate refresh-action6-import-doc --strict` and confirm it passes; confirm `git status` shows only `ACTION6-AUTO-IMPORT.md`, `README.md` and this change's directory modified.

No unit tests are added: the change is Markdown-only and a test asserting document text would only echo the source. `bash tools/build-debug.sh` is unaffected and need not be run for this change.

## Manual device checks

These are the steps the guide's test plan records; run them on a real Action 6 and write results into the guide's status line when done:

- First import, repeat import, one new photo, mixed card (JPG, DNG, video), and a card with more photos than the first page: counts and `Pictures/Action6` contents match the expected results in the guide.
- SD card and internal storage each, plus a formatted card whose numbering restarts (path-reuse caveat).
- Wi-Fi drop mid-import, low phone storage, leaving the session mid-import: the failure reporting matches what the guide describes.
- Google Photos backup of the `Action6` folder.
- A non-Action-6 DJI camera with the setting on: nothing is imported.
