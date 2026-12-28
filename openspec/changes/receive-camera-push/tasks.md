# Tasks

## 1. Camera behavior (hardware, owner approval required)

- [ ] 1.1 With a hard storage cap and no camera deletion, enable automatic backup over BLE. Record in the protocol map the accepted command, what starts a transfer, whether older recordings are included, and whether the camera resends an interrupted file after the receiver closes and reopens.
- [ ] 1.2 On the shared LAN, check the camera listing without deleting anything. Then delete one disposable test clip the owner names and confirm by listing that only it is gone.
- [ ] 1.3 Repeat reception with the camera joined to a local-only hotspot started by the app. Check on both networks whether the camera resolves an mDNS `.local` name for the phone.
- [ ] 1.4 Turn automatic backup off, erase the profile and confirm the camera returns to its own Wi-Fi. Record sanitized results in #15 and revise this plan if any assumption failed.

## 2. Receiver and inbox

- [ ] 2.1 Accept camera files that were not preselected and publish complete originals to the inbox. Test partial, preallocated, duplicate, unexpected-path, photo and LRF inputs.
- [ ] 2.2 Enforce the storage percentage, including the reserve for copies and processing. Test the exact limit, a file larger than the remaining space and resuming after space is freed.
- [ ] 2.3 Keep the destination and credentials across sessions. Support a shared network and the phone hotspot, with the listener bound to one address. Test an address change, switching networks, LAN loss, process restart, turning off with the camera reachable and unreachable.

## 3. Automatic processing

- [ ] 3.1 Cut by maximum part size at keyframes. Test a file under the limit, several parts, a boundary exactly at the limit and a keyframe interval larger than the limit.
- [ ] 3.2 Run the persistent queue: GPS, cut, chosen folder, verification, original removal. Test missing GPS, revoked folder access, a full disk and interruption at each step; the original survives every failure.

## 4. Camera deletion

- [ ] 4.1 Delete only after the inbox copy is verified and a fresh listing matches. Test a changed size, the same path and size with different content, unreadable content, reused handle, shared handle, missing entry, no reply and the setting turned off.

## 5. Interface

- [ ] 5.1 Add receive mode settings: network, storage limit, automatic processing, part size, output folder and camera deletion with its confirmation. Show receiving, limit reached, processing and failure states in the app and notification.
- [ ] 5.2 Remove the selected-file send flow and its strings and mark `configure-action6-nas` as superseded. Check string parity in six locales and update the README.
- [ ] 5.3 Run the affected JVM tests, lint and the debug build.

## 6. Hardware acceptance

- [ ] 6.1 On Samsung and Action 6, record new clips and receive them without touching the phone. Verify SHA-256 of an inbox original, the limit stop, processed parts and GPS, and that the camera copy remains with deletion off.
- [ ] 6.2 With owner approval, enable camera deletion for a disposable clip and verify that only that clip is removed.
- [ ] 6.3 Repeat reception over the phone hotspot without internet, then switch to the shared network and back without entering an address.
