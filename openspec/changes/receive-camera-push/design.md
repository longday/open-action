# Design

## Context

Verified on Action 6: the camera joins a shared LAN, accepts the phone as an authenticated SMB destination over BLE and sends a selected MP4 with its LRF. While joined, it serves originals over HTTP. Automatic backup has only ever been turned off.

Not verified: the command value that turns automatic backup on, what starts a transfer (Mimo mentions charging), whether existing recordings are sent as well as new ones, whether the camera retries or resends, and whether listing and deletion work over the LAN.

`NasBatch` accepts only preselected files. `VideoSplit` makes one cut at an owner-chosen position. `PreparedMedia` already writes GPS and saves to a chosen folder. `MediaOps.deleteFiles` addresses files by handle, and cameras reuse handles.

## Goals / Non-Goals

**Goals:** Unattended reception with bounded storage, no loss of the only copy, and results that appear in the output folder only when complete.

**Non-Goals:** Cloud upload, reception over the internet and restarting automatically after a phone reboot.

## Decisions

1. **Establish camera behavior first.** Run a supervised test with a hard storage cap and camera deletion absent. If the camera sends the whole card, the setup screen must state this before enabling. If automatic backup cannot be enabled over BLE, stop and report it in #15.
2. **Persistent destination on either network.** The camera reaches the phone over a shared Wi-Fi network or over the phone's own hotspot. Receive mode keeps its own random credentials in app-private storage excluded from backup. When the network or the phone's address changes, rewrite the camera profile over BLE before reporting ready; the owner never enters an address. A host name would avoid the rewrite, but the app cannot register a name in a router's or the hotspot's DNS, and it is not known whether the camera resolves mDNS `.local` names. Test one; use it only if it resolves on both networks. The hotspot is not an Android `Network`, so find its address through the network interfaces and bind the listener to that address only. Prefer a local-only hotspot started by the app: from Android 17 (API 37) it can request a fixed name and password; earlier versions generate new ones, so the camera must join again each time. Turning the mode off disables automatic backup, erases the profile and closes the listener. If the camera is unreachable, close the listener, invalidate the credentials and say that the camera settings remain.
3. **Limit total phone storage use.** The limit is the used percentage of the volume that holds the inbox. Reserve room for the staged file, its published copy and the processing output. The camera preallocates files, so check the declared length when a file appears. At the limit, close the listener, drop unfinished files and notify; reopen it automatically when enough space is free. Resuming depends on the camera resending the interrupted file. If it does not, automatic resume is blocked until a camera-side retry mechanism is found; the selected-file command is not a substitute, because it starts the transfer from the phone and its setup turns automatic backup off.
4. **Visible inbox.** Stage in private storage, then publish complete originals to `Movies/Open Action/Inbox` (photos to `Pictures/Open Action/Inbox`). Private storage alone would disappear with the app and could hold the only copy. LRF previews are discarded. Record the camera, path, size and SHA-256 of received files; only a matching digest marks a resend as a duplicate, because another card can reuse a path and size.
5. **Processing is a persistent queue of one.** Reuse `PreparedMedia` for GPS and folder output. Extend `VideoSplit` to cut at the last keyframe that keeps a part within the limit; sizes use 1 GB = 10^9 bytes. Non-video files are copied unchanged. A recording without reliable GPS is still delivered and reported. Verify each part's length and that it opens as a video before deleting the inbox original. After a restart, remove unfinished output and process the original again.
6. **Camera deletion is a separate, verified step.** It runs after the original is published, flushed and matches the size reported by the camera. It does not wait for processing. List the camera again immediately before deletion and require one entry with the same path and size and an unshared handle. Read that original over HTTP and compare its SHA-256 with the digest saved at receipt; if it cannot be read, keep the camera file. Never resend an unanswered delete. Any mismatch keeps the camera file.

## Risks / Trade-offs

- **Whole-card transfer** → storage limit and disclosure before enabling.
- **Automatic deletion on both sides leaves only processed parts** → camera deletion is off by default and its confirmation says so. Processing failure always keeps the inbox original.
- **Camera files are readable without a password on the joined LAN** → disclose it; use only a trusted network.
- **A constantly running receiver uses battery** → visible notification with **Stop**; no listener without the LAN.
- **BLE is shared with Remote** → receive mode holds BLE only while changing camera settings.

## Migration Plan

Off by default. Remove the per-transfer send confirmation once the new mode replaces it. Rollback turns the mode off and leaves inbox and output files in place.

## Open Questions

The supervised test answers what starts a transfer, what it includes and whether deletion works on the LAN. If deletion works only on the camera's own Wi-Fi, defer it to the next Files connection.
