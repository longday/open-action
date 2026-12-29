# Tasks

## 1. Per-revision builds

- [x] 1.1 Select the new revisions for branch creation and updates, preserve PR/manual behavior and test single, multiple, deleted and rewritten refs.
- [x] 1.2 Build each exact SHA independently, retain all checks, publish SHA-specific reports and APKs, and link verified builds from summaries. Test failure isolation and expired, mismatched or untrusted artifact handling.
- [x] 1.3 Update README download instructions for revision-specific artifacts without breaking the pinned download.

## 2. Branch acceptance

- [x] 2.1 Verify a single-commit push and a two-commit push on the feature branch. Download all three artifacts and compare COMMIT, SHA256SUMS, signature and package against the requested revisions.
- [x] 2.2 Verify installation on an isolated Android emulator, record results in GitHub #26 and leave main unchanged. Defer Samsung installation.
