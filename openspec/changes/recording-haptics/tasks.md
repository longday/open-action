# Tasks

## 1. Recording evidence and timing

- [x] 1.1 Implement a single reminder schedule over current links. Test the initial pulse, 100 ms duration, 3 s start-to-start cadence, repeated reports, multiple peers, silent expiry, stale generations, pre-record, stop and reconnection using deterministic time.
- [x] 1.2 Connect the schedule to GpsService reports and teardown with one-shot Android vibration and VIBRATE permission. Verify no dependency on GPS upload or a bound Activity, no duplicate callbacks and safe behavior when vibration is unavailable. Run debug assembly and lint.

## 2. Settings

- [x] 2.1 Add localized controls for enablement, duration in milliseconds and interval in seconds. Test persistence, valid changes during recording and rejection of nonpositive, overflowing and overlapping values. Check resource parity and the settings screen on Android.

## 3. Device checks

- [x] 3.1 Verify phone vibration requests on a physical phone with controlled recording reports, screen on and off, GPS disabled, app backgrounded and settings changed. Document OS suppression separately in #14.
- [ ] 3.2 Verify on Action 6 with camera-started and remote-started recording, stop, signal loss during recording, reconnect and service shutdown. Record observed pulses and absence of false reminders in #14.
