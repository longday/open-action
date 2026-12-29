# Design

## Context

Files already joins the camera's Wi-Fi and resumes downloads by byte range. The unmerged receive mode already has an inbox, a storage limit, size-based cutting with GPS and guarded removal from the camera. Its connection does not fit: the camera pushes over SMB, decides when to start and cannot resume a file.

DJI documents USB mode for Action 6 with Android phones: both the card and internal memory appear as a USB drive with a `DCIM` folder. This has not been tested with this camera and phone.

## Goals / Non-Goals

**Goals:** one owner-started run, two connections, no unplanned storage use, no loss of the only copy.

**Non-Goals:** background or scheduled runs, shared Wi-Fi, phone hotspot, SMB, upload to a remote server, formatting camera storage.

## Decisions

1. **The owner starts every run.** Android may ask to approve joining the camera's Wi-Fi, so background runs would not be reliable.
2. **One source interface, two implementations:** list, read from an offset, remove. Wi-Fi uses the existing media session and downloader. USB uses a document tree granted by the owner for the camera's `DCIM` folder. Android mounts the drive, so the app needs no USB protocol of its own. Rejected: claiming the USB interface directly.
3. **Transfer first, then processing.** The camera is free sooner. Peak space is all selected originals plus, for the largest one, its results and one temporary part. The reserve is therefore `largest + min(largest, part limit)`, or zero without processing. Processing removes each original before the next, so later files need no more.
4. **Selection takes the oldest first and stops at the first that does not fit.** Skipping a large old file would postpone it forever. If the first one does not fit, say how much to free.
5. **Export record:** path below `DCIM`, exact size, SHA-256 of the saved original and a digest of samples from its start, middle and end. Path and size only find a candidate: the card and internal memory, or two cameras, can hold different clips under the same path. The app then reads the same samples from the camera's file and treats it as exported only if they match. A mismatch or a failed read offers the file as new. This costs three short reads per candidate and needs no camera identity, which differs between the two connections. The Wi-Fi list has approximate sizes, so the exact size comes from the media server.
6. **Removal is off until confirmed** and requires a copy saved in this run. Wi-Fi reuses the `CameraCleanup` checks. USB deletes the exact document that was read, after comparing its size and samples. A record from an earlier run never permits removal.
7. **Originals wait in `Movies/Open Action/Inbox`,** visible to the owner if processing never completes.
8. **Replace SMB instead of keeping both.** Two similar modes would have separate settings and records. The code remains in the branch history.

## Risks / Trade-offs

- [After removal and before processing ends, the phone holds the only copy] → verify before removal, keep the original on any error, keep removal optional.
- [USB mode behaves differently from DJI's description, or the phone cannot mount the drive] → test it before writing the USB source; Wi-Fi does not depend on it.
- [Deleting over USB leaves the camera's index or preview files stale] → check on a disposable clip before enabling removal over USB.
- [The cable is pulled during a write] → the app writes to camera storage only to delete one verified file.
- [Wi-Fi speed is unknown for large batches] → measure and show the remaining time.

## Migration Plan

The receive mode was never released. Remove its code, settings and strings in the same change. A camera with the test NAS profile needs that profile erased first; it was erased on the test camera.

## Open Questions

None that change the build. Hardware checks in group 1 can disable USB or removal over USB without affecting the rest.
