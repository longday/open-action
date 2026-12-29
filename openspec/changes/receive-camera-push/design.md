# Design

## Context

Verified on Action 6 and a Samsung phone, over a shared LAN and over the phone's local-only hotspot: the camera accepts the phone as an authenticated SMB destination over BLE, accepts automatic backup being turned on (`00/2b 03 01`) and off, and sends originals with their LRF. Files grow under `NAME.<hash>.partial` and are renamed when complete. After the receiver was closed for 15 seconds and for 10 minutes, the camera reconnected on its own and sent the interrupted file again from the start. While joined, it serves its file list and originals.

Not verified: what starts an automatic transfer (reviews say connecting the charger; 15 minutes with backup on and no charging event sent nothing), whether existing recordings are sent as well as new ones, whether the camera checks the share for files it already sent, and deletion on the LAN. The transfers above were started with the start command.

`NasBatch` accepts only preselected files. `VideoSplit` makes one cut at an owner-chosen position. `PreparedMedia` already writes GPS and saves to a chosen folder. `MediaOps.deleteFiles` addresses files by handle, and cameras reuse handles.

## Goals / Non-Goals

**Goals:** Unattended reception with bounded storage, no loss of the only copy, and results that appear in the output folder only when complete.

**Non-Goals:** Cloud upload, reception over the internet and restarting automatically after a phone reboot.

## Decisions

1. **Disclose what is not known.** The confirmation before enabling says that the camera may send everything on its storage. The storage limit bounds it.
2. **New destination on every session.** The camera reaches the phone over a shared Wi-Fi network or the phone's own local-only hotspot. Each session creates random credentials and writes the phone's current IP address to the camera over BLE before reporting ready, so nothing has to survive a network or address change and the owner never enters an address. A `.local` name is not used: the camera made no mDNS query. Android chooses the hotspot's name and password and does not name its interface, so its address is the private IPv4 address that appears when the hotspot starts. After a failure the session restarts with a delay of 5 to 60 seconds.
3. **Limit total phone storage use.** The limit is the used percentage of the volume that holds the inbox. Reserve room for the rest of every staged file plus copies of the largest one: one for the inbox, two more with processing. Files grow as they arrive, so ask the camera for the full length over HTTP. At the limit, close the listener with the same credentials and drop unfinished files; reopen it when the interrupted files fit. The camera then resends them.
4. **Visible inbox.** Stage in private storage, then publish complete originals to `Movies/Open Action/Inbox` (photos to `Pictures/Open Action/Inbox`). Private storage alone would disappear with the app and could hold the only copy. LRF previews are discarded. Record the camera, path, size and SHA-256 of received files; only a matching digest marks a resend as a duplicate, because another card can reuse a path and size.
5. **The inbox is the processing queue.** One file at a time: GPS, cut at the last keyframe that keeps a part within the limit (1 GB = 10^9 bytes), chosen folder. Non-video files are copied unchanged. A recording without reliable GPS is still delivered and reported. Verify each part before deleting the inbox original. A failed file stays in the inbox until **Retry processing** or the next start. After a restart, remove unfinished output and process the original again.
6. **Camera deletion is a separate, verified step.** It runs after the original is published, flushed and checked by SHA-256 against the received file, and does not wait for processing. List the camera in full immediately before deletion and require one entry with the same path and an unshared, unique handle, present in only one camera store. Its length and samples from the start, middle and end must match. Reading the whole original back would repeat the entire transfer; the samples tell apart another recording with the same name and length. A repeated file is never deleted from the camera, because the earlier phone copy may be gone. Never resend an unanswered delete. Any doubt keeps the camera file.

## Risks / Trade-offs

- **Whole-card transfer** → storage limit and disclosure before enabling.
- **Automatic deletion on both sides leaves only processed parts** → camera deletion is off by default and its confirmation says so. Processing failure always keeps the inbox original.
- **Camera files are readable without a password on the joined LAN** → disclose it; use only a trusted network.
- **A constantly running receiver uses battery** → visible notification with **Turn off**; a wake lock only while files arrive or are processed.
- **BLE is shared with Remote** → receive mode holds BLE only while changing camera settings. Remote does not connect automatically while the mode is on. If the owner connects it, turning the mode off and recovering a lost network wait for it to disconnect.
- **The camera stops answering BLE after its file list was read** → release BLE before any listing and open a new connection to restore the camera.

## Migration Plan

Off by default. Remove the per-transfer send confirmation once the new mode replaces it. Rollback turns the mode off and leaves inbox and output files in place.

## Open Questions

What starts an automatic transfer and what it includes: reconnect the camera's charger while the mode is on. Whether removing files from staging makes the camera send them again on the next charge; repeats are recognized by SHA-256 and not kept twice. Whether deletion works on the LAN: needs a disposable clip the owner names.
