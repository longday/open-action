# Design

## Context

The existing Files workflow joins a camera access point, lists media over DUML and downloads via HTTP. In [the physical test](https://github.com/longday/open-action/issues/7#issuecomment-8121746973), Mimo instead returned the phone to the LAN and the camera wrote to an SMB share. The experiment used a shell process and an internet-capable LAN. It did not establish Android app UID support, offline provisioning or the command format.

## Goals / Non-Goals

**Goals:** Keep one owner of camera connectivity, separate device acknowledgment from receiver evidence, and make setup possible on a phone with no Mimo state.

**Non-Goals:** No dependency on a vendor account, lab credentials, router API, root, shell processes or a permanent file server. Do not automate another application or emulate camera delivery by downloading over HTTP.

## Decisions

1. **Prove the camera interface before exposing controls.** Use the existing paired BLE session and DUML framing where verified. The observed transition, camera scan, `startTransferNetdiskTokenFile`, `setAutoUpload` and `startTransferNetdiskFileListFile` are evidence of operations, not wire formats. Establish endpoint, framing, selection identity, response status and offline prerequisites with documented interfaces and sanitized test fixtures. Verify a fresh setup without previously linked credentials on a LAN without WAN access. Do not guess command IDs or reuse Mimo state. If provisioning requires a vendor service, record the constraint in #15 rather than presenting an offline success.
2. **One transfer session owns the network change.** Snapshot the selected manifest entries before releasing the camera network. Restore the phone LAN, resolve its current address, reconnect BLE and obtain the camera’s own network list. A different band on the same LAN is valid. Bind the receiver before configuring the destination. Check camera responses, keep automatic backup off and submit the selection only on explicit delivery. Cancel stale callbacks on retry; a scan timeout requires a fresh session, not repeated writes on an unresponsive link.
3. **Use a maintained SMB implementation inside the Android application sandbox.** Qualify it for the target ABI, distribution terms, signed authenticated sessions and path confinement before adding it. Test TCP 445 under the actual app identity; a shell bind is insufficient. Use a user-started foreground transfer with a visible stop action, one LAN address, no guest access or discovery, session credentials and a private staging root. Avoid LAN wildcard binding and general storage permissions. Dispose of credentials and release sockets and network requests on every terminal path.
4. **Track incoming files against the selection.** Observe writes and final names rather than treating allocated size as progress. The camera preallocated `*.MP4.partial` and wrote a sibling LRF. Match the final closed original to its manifest entry and expected byte count, reject unexpected paths, keep companions out of Prepare and publish through the existing local-media path. If byte progress is unknown, show the active stage. Preserve earlier completed items on cancellation and clean only session-owned staging data.
5. **Setup and delivery are separate steps of one session.** The receiver address and credentials exist only for that session, so a stored setup would point nowhere. After setup the app waits for an explicit send, up to five minutes. Until then no job exists on the camera, and any file received is a failure. This costs one extra tap per transfer.

## Risks / Trade-offs

- **Offline or firmware restrictions** → verify a clean profile, not just the previously configured unit. Keep unsupported states distinct from transport failures.
- **Network isolation, port conflicts or Android service restrictions** → fail before submitting a job; direct download remains available.
- **Local traffic confidentiality** → signed SMB is not necessarily encrypted. Disclose the network scope before starting and use only a trusted LAN. Never record raw credential-bearing messages.
- **Large recordings** → stream to bounded storage, check available space and use full digest comparison in hardware acceptance rather than hashing every import twice.

## Migration Plan

No existing profile migration. Keep NAS opt-in and independent of stream profiles. Rollback removes the entry point and stops the receiver without touching exported media, camera recordings or existing HTTP settings. Disabling the listener invalidates its session credentials even if the camera retains a destination.
