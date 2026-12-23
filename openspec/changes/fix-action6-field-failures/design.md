# Design

## Context

See proposal.md. The two readable JPEGs ended in FF D9 followed by 872 zero bytes. GattClient waits for the MTU callback to discover services; rejected requests currently only log. WifiDatalinkFlow records interrupted work on loss only while a transfer is running. DownloadCoordinator checks for resumption on both rejoin and worker exit. The second interruption did not establish whether Android lost the network or only HTTP failed. RemoteTelemetry selects text or numeric details; numeric reports can lack a resolution.

## Goals / Non-Goals

**Goals:** Keep recovery owned by the current connection, limit retries and preserve media bytes and user intent.

**Non-Goals:** No radio reset, new camera commands, changed camera protocol timing, automatic import enablement, media deletion, or invented resolution mappings. No claim that software can prevent physical link loss.

## Decisions

- **JPEG:** Keep JpegOutput streaming. Remember whether the last non-padding suffix was an adjacent FF D9. Zeroes after FF alone must break marker adjacency. Invalidate an earlier marker on subsequent content and keep looking for the final marker. Do not strip bytes, accept arbitrary trailers or buffer the file. Preserve fetch status, size and publication gates before ledger updates.
- **BLE:** Propagate setup stage and platform status from GattClient to the owning remote or Offload attempt. Distinguish local closure from unexpected disconnect. Replace the 12-second connection deadline at link-up with one 40-second setup deadline. MTU expiry is terminal, including on reconnect. Close the failed client before retrying other transient failures once; invalidate pending timers and callbacks on completion, cancellation or replacement. Do not advance discovery on an unconfirmed MTU, retry a live session or repeat pairing approval. Use localized terminal feedback instead of an unbounded reconnect loop.
- **Wi-Fi:** Bind gallery status and retry decisions to the current camera network generation. Ignore stale loss callbacks, and treat a failed bind as unusable. Preserve the existing three-rejoin bound. Correlate transport failure, loss and teardown in either order, retaining interrupted job identities independently of the worker-running flag. Reuse the two existing resume entry points and consume pending work once, after successful binding and worker exit. If HTTP fails without network loss, use bounded transport recovery, not a fabricated AP disconnect. Preserve range and size checks and the existing no-progress guard; never requeue unrelated failures. Avoid rebuilding the gallery on each rejoin.
- **Remote:** Trace the reported format through decoding and session updates. Prefer a verified format mapping when available; otherwise retain only confirmed resolution for compatible partial updates, never an entire stale status or a guessed 4K default. Preserve explicit mode changes and unknown values. Use wrapping and content-sized Views instead of smaller text or truncated translations.

## Risks / Trade-offs

- Concurrent callbacks → exercise both orders, duplicate events and obsolete sessions with deterministic JVM tests.
- Repeated radio failure → bounded wait, one actionable terminal error and explicit retry. Keep diagnostics free of identifiers, credentials and coordinates.
- Delayed status updates → discard conflicting state on configuration changes and test camera switches.
- Taller controls → check scroll reachability and touch targets at enlarged font sizes.
