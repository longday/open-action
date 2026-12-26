# Tasks

## 1. Camera card and navigation

- [x] 1.1 Stack Files and Stream beside double-height Remote for supported models. Verify the 1:3 width and full-height hit area in both themes, including long labels and an unsupported model with one row.
- [x] 1.2 Route the card and advanced entry to the same camera by address. Cover offline discovery, competing GPS and wrong-device callbacks in navigation and availability tests.

## 2. Stream screen and lifecycle

- [x] 2.1 Replace modal setup with grouped dashboard controls in all supported locales. Verify saved settings, capability-specific stabilization, masked secrets and link restrictions on a narrow screen with the keyboard open.
- [x] 2.2 Expose progress, Cancel, Stop, battery and persistent failure feedback. Test Back, re-entry, conflicting starts, stale callbacks and safe status text. Verify the stream banner opens controls.
- [x] 2.3 Update user instructions and localized hints. Check that every described route leads to the visible action and no hint says a status tap stops a stream.
- [x] 2.4 With a nearby camera, verify validation of empty destination and network fields and confirm that the GPS banner still opens Remote.

## 3. Integration

- [x] 3.1 Run `bash tools/build-debug.sh`. Check light and dark layouts, rotation and large text on Android. Verify no overlap or clipped actions.
- [ ] 3.2 On a supported camera and a local receiver verify start, cancel while connecting, live frames, Back and re-entry, explicit stop, failed join, recovery and rediscovery. Verify no external publication.
  - Samsung + Action 6, LAN-only FFmpeg null output: Start `bbb4` and Stop `bbb5` returned `0`. Normal Stop ended reception after 691 observed frames. After receiver loss, the camera acknowledged Stop after three sends (4.63 s) and was rediscovered in 4.29 s. Reopening the receiver without Start yielded no frames for 22.37 s and 22.35 s respectively.
  - Cancel during setup sent no Start and yielded no frames. Cancelling 147 ms after sending Start yielded four frames before shutdown. The late Start reply did not confirm Stop; a separate Stop reply arrived 1.20 s after the command. No frames returned in 22.36 s.
  - **Earlier failure on immediate receiver loss:** Back and re-entry preserved the stream. With Wi-Fi unchanged, Stop was tapped 132 ms after the receiver exited. The camera acknowledged Stop (`bbb5`, code `0`) after two sends in 2.124 s, but the reopened receiver decoded 41 frames at 14.47 s without a new Start. The phone offered Start while the camera showed “Livestream connection failed”.
  - Samsung + Action 6, local debug `1e2ad54`, LAN-only FFmpeg, one run per timing. Stop at +125 ms: receiver warning 5.85 s after the acknowledgement, no reply to retries, `STOP_UNCONFIRMED`. Stop after warning at +8.404 s: three sends without a reply, `STOP_UNCONFIRMED`. Receivers reopened after Stop were still listening with no frames at +32.19 s and +47.67 s from loss respectively. Both scans rediscovered the camera. Separate Stop commands 45.1 s and 50.5 s after the last unanswered send returned `bbb5 rc=0`.
  - Same build: an idle camera also returned `bbb5 rc=0` in 81 ms. Repeating immediate Stop at +138 ms yielded `STOP_ACKNOWLEDGED`, no warning and no frames on the reopened listener at +41.78 s.
  - First rediscovery control (`1e2ad54`, one run): Stop at +8.28 s after receiver loss followed the warning. Three sends went unanswered. The camera reappeared 4.16 s after `STOP_UNCONFIRMED`. A separate Stop 3.90 s after rediscovery also went unanswered on all three sends. The reopened receiver was still listening with no frames at +43.58 s. Another Stop 30.03 s after the first separate Stop returned `bbb5 rc=0` in 114 ms. Reconnecting alone did not restore replies in this trial; the late reply does not establish when video stopped.
  - CI APK `1e2ad54`, Samsung + Action 6, one run: after 40 frames, dropped the LAN receiver and tapped Stop 8.34 s later. Relative to the first receiver warning, sends at +0.14, +2.14, +4.15 s and after rediscovery at +20.49, +22.50, +24.50 s went unanswered. After the second rediscovery the send at +40.50 s received `bbb5 rc=0` in 82 ms. No frames arrived during 65.44 s of observation on the reopened listener. This does not distinguish delayed recovery from acknowledgement while idle.
  - CI APK `1e2ad54`, same devices, no-Stop control: reopened FFmpeg 8.44 s after loss. It reported 50 frames at +16.11 s without another Start. Stop with the receiver connected then returned `bbb5 rc=0` and FFmpeg exited normally.
  - With Stop after the first warning, three sends produced an acknowledgement 6.78 s after the first send. The reopened FFmpeg exited 251 without reporting frames at +13.29 s. A replacement listener started at +21.44 s and received no frames in 62 s. The gap includes the recovery time seen in the no-Stop control.
  - Repeat with automatic listener replacement: Stop after the warning was acknowledged in 6.69 s. FFmpeg started at +7.29 s, reported no frames and exited 251 (input/output error) after 38.60 s. The replacement was listening within 0.29 s of detecting the exit and reported no frames in 63.23 s. No decoded video was observed; the input error does not rule out a connection attempt.
