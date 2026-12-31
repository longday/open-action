# Proposal: Refresh the Action 6 import document

## Why

`ACTION6-AUTO-IMPORT.md` is the only document `README.md` links as "the import test plan", and it still describes a different product: a patch to apply to upstream Osmosis commit `0de3bfc`, built with `git apply` and a cloud-build note, "not a production APK". The importer now ships in this repository (`net/Action6PhotoImporter.kt`, hooked from `ui/MainActivity.kt`) and builds with `bash tools/build-debug.sh`. A reader following the document would clone the wrong repository and would not learn the real limits: first catalogue page only, JPG only, Action 6 only, started only through Offload, `Pictures/Action6` as the single destination.

## What Changes

- Rewrite `ACTION6-AUTO-IMPORT.md` as the guide and device test plan for the importer in this app. It keeps its file name so the `README.md` link stays valid.
- Document, in user terms, how the importer behaves today: where the setting lives and its default, when a run starts, what is imported and what is not, where files go and how they are named, how duplicates and retries work, how failures are reported, and what Google Photos does.
- State the known limits explicitly: newest catalogue page only (older pages loaded by scrolling are never imported), JPG/JPEG only (no DNG, video), Osmo Action 6 only, started once per connection when the manifest arrives and only from an Offload connection the user opens (no background discovery, no screen-locked connection), retries only on a later Offload open and only for photos still on the first page, no retry in the background, no simultaneous GPS mode guarantee.
- Replace the apply-a-patch and cloud-build sections with the repo's own build and CI instructions (`tools/build-debug.sh`, `open-action-debug` artifact), without claiming hardware results that do not exist.
- Replace the three-sentence test paragraph with a numbered device test plan whose steps each have an expected result, including one step per documented limit and the failure paths.
- Align the "Current prototype" paragraph and link text in `README.md` with the rewritten document so the two never disagree.
- Wording for failure reporting follows `improve-action6-import-feedback` once that change is implemented (reason summary dialog, interrupted runs not counted as failures).

Non-goals: any code change (including making the importer walk older pages, accept RAW/video, or retry in the background), changing the setting label or any string, editing `OSMOSIS-UPSTREAM.md` or `EASY-ACTION-PARITY.md`, new screenshots, publishing or release instructions, and claiming hardware verification that has not been performed.

## Capabilities

### New Capabilities
- `action6-import-docs`: What the user-facing Action 6 import documentation must state, so it stays accurate about behavior, limits, build and device testing.

### Modified Capabilities

None (no spec exists yet under `openspec/specs/`).

## Impact

- `ACTION6-AUTO-IMPORT.md`: full rewrite.
- `README.md`: the "Current prototype" paragraph and the link text on the last line.
- No file under `app/` changes; no strings, tests, protocol bytes or timing are touched.
- Ordering: implement after `improve-action6-import-feedback`, so the failure-reporting section describes shipped behavior (see design.md, Dependencies).
