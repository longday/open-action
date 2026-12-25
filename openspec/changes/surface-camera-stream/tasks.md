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
  - **Failed on immediate receiver loss:** Back and re-entry preserved the stream. With Wi-Fi unchanged, Stop was tapped 132 ms after the receiver exited. The camera acknowledged Stop (`bbb5`, code `0`) after two sends in 2.124 s, but the reopened receiver decoded 41 frames at 14.47 s without a new Start. The phone offered Start while the camera showed “Livestream connection failed”. Recheck both immediate Stop and Stop after the receiver warning before closing.
