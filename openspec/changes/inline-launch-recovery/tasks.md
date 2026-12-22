# Tasks

## 1. Attribute connection failures

- [ ] 1.1 Carry attempt origin through immediate rejection and first-connect failure in GpsService. Test both launch exits against manual starts on opted-in cameras, link loss and global Bluetooth failures.
- [ ] 1.2 Expose per-address launch failures across listener reattachment without opening retry dialogs. Test independent same-name peers, replacement, success, forget, opt-out and late callbacks.

## 2. Recover from the card

- [ ] 2.1 Render localized feedback and an accessible recovery action in CameraLibraryView. Test reordering, retained measurement times, wake eligibility changes, expiry and resume. Verify all six locales with lint.
- [ ] 2.2 Route explicit taps through existing manual retry and wake guards. Test duplicate taps, stale actions, wrong-address prevention and no automatic wake, disconnect or import.

## 3. Integration

- [ ] 3.1 Run bash tools/build-debug.sh and openspec validate inline-launch-recovery --strict. Check My cameras on Android with an unreachable saved camera, settings open during failure, rotation, large text and access to history and Files. Record physical wake separately from UI verification.
