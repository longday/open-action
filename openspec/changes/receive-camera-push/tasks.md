# Tasks

## 1. Camera behavior (hardware, owner approval required)

- [ ] 1.1 With automatic backup on, reconnect the camera's charger. Record what starts a transfer and whether older recordings are included. Done: accepted commands and resending after the receiver closes and reopens.
- [ ] 1.2 Delete one disposable test clip the owner names over the LAN and confirm by listing that only it is gone. Done: listing over both networks.
- [x] 1.3 Repeat reception with the camera joined to a local-only hotspot started by the app. Check on both networks whether the camera resolves an mDNS `.local` name for the phone.
- [x] 1.4 Turn automatic backup off, erase the profile and confirm the camera returns to its own Wi-Fi. Record sanitized results in #15 and revise this plan if any assumption failed.

## 2. Receiver and inbox

- [x] 2.1 Accept camera files that were not preselected and publish complete originals to the inbox. Test partial, preallocated, duplicate, unexpected-path, photo and LRF inputs.
- [x] 2.2 Enforce the storage percentage, including the reserve for copies and processing. Test the exact limit, a file larger than the remaining space and resuming after space is freed.
- [x] 2.3 Set the destination over BLE for every session on a shared network or the phone hotspot, with the listener bound to one address. Checked on hardware: both networks, process death with the mode on, turning off.
- [ ] 2.4 Check on hardware: LAN loss, and turning off with the camera unreachable.

## 3. Automatic processing

- [x] 3.1 Cut by maximum part size at keyframes. Test a file under the limit, several parts, a boundary exactly at the limit and a keyframe interval larger than the limit.
- [x] 3.2 Process inbox files: GPS, cut, chosen folder, verification, original removal. Checked: missing GPS, missing folder, retry, process death.
- [ ] 3.3 Check a full disk and interruption in the middle of writing a part.

## 4. Camera deletion

- [x] 4.1 Delete only after the inbox copy is verified and a fresh listing matches. Test a changed size, the same path and size with different content, unreadable content, reused handle, shared handle, missing entry, no reply and the setting turned off.

## 5. Interface

- [x] 5.1 Add receive mode settings: network, storage limit, automatic processing, part size, output folder and camera deletion with its confirmation. Show receiving, limit reached, processing and failure states in the app and notification.
- [x] 5.2 Remove the selected-file send flow and its strings and mark `configure-action6-nas` as superseded. Check string parity in six locales and update the README.
- [x] 5.3 Run the affected JVM tests, lint and the debug build.

## 6. Hardware acceptance

- [ ] 6.1 On Samsung and Action 6, receive new clips without touching the phone. Done with transfers started by the start command: limit stop and continuation, processed parts with GPS, screen off, repeated file.
- [ ] 6.2 With owner approval, enable camera deletion for a disposable clip and verify that only that clip is removed.
- [x] 6.3 Receive over the phone hotspot, then over the shared network, without entering an address.
