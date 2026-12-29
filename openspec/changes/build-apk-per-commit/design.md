# Design

## Context

The current workflow checks out the event revision and writes GITHUB_SHA to COMMIT. For a multi-commit push that variable always identifies the tip. The build script already covers JVM tests, lint and assembly.

## Goals / Non-Goals

**Goals:** Cover branch creation and updates, avoid duplicate verified builds, isolate failures and make each download traceable.

**Non-Goals:** Release signing, permanent hosting, changing the Android app, publishing to main or installing on Samsung.

## Decisions

- Select commits from the push event and Git history. Use the before/after range on updates; for new branches exclude pre-existing history rather than walking from the zero SHA. Ignore deleted branches. Keep manual and PR verification on the requested SHA.
- Separate planning from independent build jobs with fail-fast disabled. Check out the exact SHA with recursive submodules and compare HEAD before building. Keep wrapper validation, JDK 21, the pinned SDK, tests, lint, signature and package checks. Give APKs and test reports revision-specific names.
- Use read-only Actions metadata to locate unexpired matching artifacts from trusted repository push runs. Do not trust PR artifacts, branch names, or the latest APK alone. Use the checked-out SHA for COMMIT and link the artifact in the job summary. A missing or unverifiable candidate requires a build.
- Test on the dedicated branch. Use meaningful implementation and documentation commits for the single and double push; download and independently check all three archives.

## Risks / Trade-offs

- Per-revision checks cost extra runner time. Reuse existing builds and respect GitHub matrix limits; never silently drop a revision.
- A failed or expired artifact is not proof. Report the failing SHA and do not substitute the tip. Check installation separately on an isolated Android emulator; physical phone verification is deferred.
