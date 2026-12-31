# debug-apk-distribution Specification

## Purpose

Let testers retrieve a verified Open Action debug build for each revision introduced by a branch push.

## Requirements

### Requirement: Independent revision results
A branch push SHALL report a separate result for each new commit, including intermediate commits. Failure of one revision MUST NOT cancel the others or substitute a different build.

#### Scenario: New branch with two changes
- **WHEN** a branch based on existing history is pushed with two new commits
- **THEN** both new revisions have separate results without rebuilding the shared history

#### Scenario: Broken intermediate revision
- **WHEN** an intermediate revision fails verification and its successor succeeds
- **THEN** the summary identifies the failed SHA and provides the successful APK for its successor

### Requirement: Verifiable download
The run SHALL link each available APK by full commit SHA. Each archive MUST contain the debug APK, COMMIT and SHA256SUMS. Publication requires successful tests, lint, package and signature checks.

#### Scenario: Exact build already available
- **WHEN** a verified, unexpired push artifact for the same revision exists
- **THEN** the summary links that artifact without rebuilding it

#### Scenario: Download an intermediate build
- **WHEN** a tester downloads an intermediate revision from the summary
- **THEN** COMMIT identifies that exact revision and SHA256SUMS verifies the packaged APK
