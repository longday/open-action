# Design

## Context

Files already joins the camera's Wi-Fi and resumes downloads by byte range. The unmerged receive mode already has an inbox, a storage limit, size-based cutting with GPS and guarded removal from the camera. Its connection does not fit: the camera pushes over SMB, decides when to start and cannot resume a file.

DJI documents USB mode for Action 6 with Android phones: both the card and internal memory appear as a USB drive with a `DCIM` folder. Confirmed on the test camera and phone.

## Goals / Non-Goals

**Goals:** one owner-started run, two connections, no unplanned storage use, no loss of the only copy.

**Non-Goals:** background or scheduled runs, shared Wi-Fi, phone hotspot, SMB, upload to a remote server, formatting camera storage.

## Decisions

1. **The owner starts every run.** Remote usually holds the camera's only Bluetooth connection, so a Wi-Fi run disconnects it first, except while recording, and lets it reconnect afterwards. Android may ask to approve joining the camera's Wi-Fi, so background runs would not be reliable.
2. **One source interface, two implementations:** list, read from an offset, remove. Wi-Fi uses the existing media session and downloader. USB uses a document tree granted by the owner for the camera's `DCIM` folder. Android mounts the drive, so the app needs no USB protocol of its own. Rejected: claiming the USB interface directly.
3. **Process each original while the next one is copied.** Results appear during the run, and little is left to do after the transfer. One original at a time, from the same stored queue that survives a restart. Processing copies data without encoding, so it mostly waits for storage. The limit check keeps the whole reserve free besides the file being copied, so near the limit the transfer waits until the current original is processed. A video that needs a location estimate waits for the first later fix. When the run ends normally without one, the video is saved without a location. The last fix before a waiting video is stored with it and disappears when the video is processed or its scenario is deleted. Processing can fall behind, so the plan still counts every original: peak space is all selected originals plus, for the largest one, its results and one temporary part. The reserve of one file is therefore its size, plus one part if it is cut, or zero if it is published directly; the largest reserve counts. Processing removes each original before the next, so later files need no more.
4. **Selection takes the oldest first and stops at the first that does not fit.** Skipping a large old file would postpone it forever. If the first one does not fit, say how much to free.
5. **Export record:** path below `DCIM`, exact size and a digest of samples from its start, middle and end. Path and size only find a candidate: the card and internal memory, or two cameras, can hold different clips under the same path. The app then reads the same samples from the camera's file and treats it as exported only if they match. A mismatch or a failed read offers the file as new. This costs three short reads per candidate and needs no camera identity, which differs between the two connections. The Wi-Fi list has approximate sizes, so the exact size comes from the media server. A partial file is continued only if samples of the part already on the phone match the camera's file; otherwise the copy starts over. A copy is verified by its length and by comparing the same samples read from the camera again; hashing the whole file would need a second full read.
6. **Removal is off until confirmed** and requires a copy saved in this run. Over Wi-Fi the camera deletes by handle, so a file is kept if its handle is shared or repeated, the list is incomplete, the path exists on both storages, or it belongs to a burst or has a DNG or WAV companion. USB deletes the exact document that was read, after comparing its size and samples, and then the video's low-resolution copy (LRF) next to it and both thumbnails, as the camera does over Wi-Fi. Thumbnails are in `MISC/THM`, so a scenario with removal asks for that folder too; without it they stay. They also stay while another file with the same name, such as a DNG, is on the card. A record from an earlier run never permits removal.
7. **Originals wait in `Open Action/Inbox`** inside `Movies`, `Pictures` or `Download`, visible to the owner if processing never completes. A file that needs no tag, cut or chosen folder is published in `Open Action` itself, as are results without a chosen folder.
8. **Replace SMB instead of keeping both.** Two similar modes would have separate settings and records. The code remains in the branch history.
9. **The service is not restarted by Android.** A restart from the background can be refused, and a transfer needs the camera. Unfinished processing continues when the app opens. Android kills an app that has a file open on an unplugged drive, so a cut transfer is remembered and explained at the next start.
10. **The app opens the folder dialog at `DCIM`,** because Android refuses access to the root of some drives. The dialog for results opens in the phone's `Movies`: Android would otherwise return to the last place, which can be the camera.

11. **A preview is a clip of its own that points to its original.** It is copied before the original, has its own record and is processed with the cuts planned for the original. The camera does not list previews over Wi-Fi, so their address is derived from the original's path and checked with the media server. Over Wi-Fi the camera deletes by handle and takes the preview along, so keeping previews also keeps originals there.

## Risks / Trade-offs

- [After removal and before processing ends, the phone holds the only copy] → verify before removal, keep the original on any error, keep removal optional.
- [USB mode behaves differently from DJI's description, or the phone cannot mount the drive] → test it before writing the USB source; Wi-Fi does not depend on it.
- [The camera may still list a clip deleted over USB] → checked: after leaving USB mode the camera listed 78 clips, without the deleted one.
- [The cable is pulled during a write] → the app writes to camera storage only to delete one verified file.
- [Wi-Fi speed is unknown for large batches] → about 14 MB/s on the test phone, 32 MB/s over USB; show the remaining time.

## Migration Plan

The receive mode was never released. Remove its code, settings and strings in the same change. A camera with the test NAS profile needs that profile erased first; it was erased on the test camera.

## Open Questions

None that change the build. Hardware checks in group 1 can disable USB or removal over USB without affecting the rest.
