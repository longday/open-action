# Design

## Context

See proposal.md and #13. `DownloadCoordinator` couples worker callbacks to the active Views and `CameraNetwork` request. `MediaDownloader` already handles Range and pending MediaStore rows, but keys them by path. A burst selection key can differ from the actual frame. `ImageLoader` already fetches a JPEG head. `DroneSession` and `DcfRecords` already contain model-specific handling absent from parts of ROADMAP.md. Verify gaps before extending them.

## Goals / Non-Goals

**Goals:** Preserve one transfer owner and one result per item. Separate software acceptance from proof on physical devices. Land each issue independently with localized Views and focused tests.

**Non-Goals:** No permanent background scanner, automatic import, new NAS flow, inferred model support, camera deletion or changes to recording and GPS behavior.

## Decisions

1. **Move execution, not Views, out of the activity (#18).** Use a user-started Android dataSync foreground service with a private, versioned queue journal. A worker tied to the Activity cannot survive recreation; a deferred scheduler cannot assume the camera AP remains available. The service owns the active transfer and its session resources, including the current AP request and datalink. Files observes immutable progress and supplies foreground-only permission and rejoin UI. Keep one binding owner, retire old callbacks by generation and release the lease when neither consumer needs it. Never hold an Activity from the service. Do not silently extend drone sessions.
2. **Recover from evidence, not a saved byte counter.** Journal the camera, storage, actual file identity, selection key, trim or original, destination workflow, pending URI and completed results. Do not store credentials in the journal. Validate identity against a fresh manifest after process death before reopening the pending row; reconcile publication that raced a crash. Treat unmatched legacy partials as unverified, not safe to append or delete. Continue existing bounded network recovery while connected. Pause quiesces the writer and keeps resumable state; cancel invalidates the run and stops retries. Explicit Close app wins over recovery. Keep full-body HTTP checks; restart trims that cannot resume safely.
3. **Render the same state in Files and notifications (#18–19).** Use run-scoped actions, a private lock-screen preview and existing task navigation. Respect notification denial and Android service limits. Defer Prepare until foreground return. Publish per-item outcomes distinguishing new originals, already saved items, trims and failures; a boolean success cannot distinguish them. A gallery-session set keyed by source and actual member drives a separate accessible tick. Do not scan MediaStore to recreate it. A transient network recovery is not a new gallery.
4. **Bound metadata to the selected item (#20).** Reuse the original JPEG head before extracting the thumbnail. Use bounded MP4 track/sample reads and confirmed field mappings, separate from GPS rewriting. Do not infer exposure from a mode label or send unverified aircraft requests. Cache by source identity, discard stale callbacks and render absent fields as absent. Keep preview responsive when metadata fails.
5. **Separate system association from BLE readiness (#21).** Use system selection where supported, retain manual discovery for legacy or refused associations, and funnel both into existing per-address admission and pairing. Check actual permissions and Android API support. Do not bulk-associate saved cameras, grant exemptions or turn a presence event into a user command.
6. **Verify the transport before binding the UI (#22–24).** Inspect Android USB host descriptors and owner-approved interfaces first. For confirmed MTP use Android MTP object handles; for system-mounted storage use a user-granted document tree. Do not assume either mode or implement raw block writes. Map read-only sources into existing publication and Prepare rules. Keep indexed Action and aircraft paths separate: test existing DCF URLs, list strides, approval and lease release against fixtures, then change only evidenced model-specific gaps. Identify a working source before enabling original transfer.
7. **Classify disconnects by phase (#25).** Preserve #17 initial Android failure categories and WPA fallback. After binding, use the current network owner and explicit exit intent to distinguish transport loss from rejection. Retry only eligible work. Keep Xtra and Nano acceptance separate from Action 6 and Remote.

## Risks / Trade-offs

- Background service start denied, timed out or interrupted → expose a recoverable state; never claim a transfer is running without an owner.
- Storage or camera changes during downtime → refuse mismatched resume; protect prior results and unrelated files.
- Shared gallery callbacks → define the original completion event in #18 before integrating #19; metadata parsing and device fixtures can proceed independently.
- Hardware unavailable → record model, transport and evidence in the linked issue. Do not close physical checks using simulated results. Never log credentials, raw identifiers or private media.

## Migration Plan

Land queue and service ownership before wiring completion marks. Keep the existing gallery, manual BLE, direct download and saved camera paths usable throughout. Roll back a transport independently; stop any active work before replacing a service build. Preserve completed MediaStore items and ignore unsupported journal versions without deleting user data.
