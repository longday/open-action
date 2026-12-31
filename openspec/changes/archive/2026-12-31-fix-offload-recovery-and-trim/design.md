# Design

## Context

On Samsung, both phone radio interruptions produced onLost followed by onUnavailable. A direct retry did not restore the link; a fresh BLE Offload restored it and the original partial rows resumed at 3 and 5 MB. The portrait preview measured the end marker at zero width once the start label expanded. The MediaStore query only matches an exact name, while Android published two equal full videos under numbered names.

## Goals / Non-Goals

Recover the current Action 6 job in place. Preserve manual retry, capture commands, gestures, accessibility, the discovery flow and existing media. Do not add broad media permissions, change radio settings, alter protocol bytes or infer that inaccessible files are saved.

## Decisions

- Keep recovery tied to the current camera and request generation. Wait for Wi-Fi enabled before requesting a network after radio loss, with a deadline and cleanup on teardown. If the AP has gone away, reuse the same camera's existing BLE Offload wake and datalink setup, not just another network request. Preserve pending jobs and trims instead of running initial gallery/import side effects. Validate camera reachability before releasing the recovery gate. Reuse DownloadRecovery's single-writer and retry limits, including worker exit races. Do not loop on explicit denial, cancellation or permanent errors.
- Keep both time marks in a dedicated flexible row, leaving playback and frame capture their own space. Reuse existing labels and handlers. Avoid shrinking type or hiding times.
- On successful full-video publication retain the resulting URI against the source clip identity. Validate readability, completed state, exact destination directory and file identity before reuse. Keep exact-name behavior where valid; for previously published numbered files require a strict numeric sibling and positive matching size, not a broad prefix. Do not require manifest byte equality for a known published mapping. Use the same lookup for badges, download and sharing. Do not count trims, pending rows, other folders or stale URIs.
- Order the connected dashboard by use: active camera and compact status, shutter with stop/highlight as applicable, mode and quick switch, telemetry, occasional tools, GPS, search, settings and help, then a separated Disconnect. Center the shutter on both axes of the initial viewport, independent of recording and lock state. Put status above it in portrait or alongside it in short landscape windows. Do not reorder views on every status tick or place a different action under a gesture in progress. Keep a compact lock icon with localized accessible text and visible unlock guidance. Preserve the idle discovery route.

- Reuse the existing history and shooting-mode actions on the corresponding tiles. Distinguish them from read-only values. Persist each inline preference independently and keep appearance separate.
- Store an optional display name separately by Bluetooth address. Never use the display name for model detection or network credentials. Remove it when forgetting the camera.

## Risks / Trade-offs

- Android can require manual approval or hide other installations' media. Never bypass prompts or claim unreadable files; recognize the first copy published by this installation on subsequent requests.
- Recovery can race a new connection or an old worker. Reject stale callbacks and verify one writer across both interruption orders. Bound time spent waiting and expose a retry on exhaustion.
- Larger type and multiple cameras can displace controls. Verify portrait and landscape geometry and locked, unknown and active states separately from hardware commands.
