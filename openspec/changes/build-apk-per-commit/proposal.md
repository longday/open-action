# Proposal

## Why

A push can contain several revisions. Today only its tip has a downloadable APK, so testers cannot compare adjacent commits without building them locally (#26).

## What Changes

- Provide a verified debug APK or an explicit failure for every new commit on a pushed branch, including new branches.
- Link artifacts by full SHA in Actions summaries and reuse verified, unexpired builds for the same SHA.
- Keep pull requests and manual runs scoped to the requested revision.

## Capabilities

### New Capabilities
- `debug-apk-distribution`: retrieve and verify the debug build for a particular revision.

### Modified Capabilities

## Impact

GitHub Actions, artifact storage and README download instructions. No release signing, production publishing, camera changes or changes to main during verification.
