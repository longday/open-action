# Tasks

## 1. Local processing

- [ ] 1.1 Implement the Action 6 timed GPS reader and lossless MP4 location writer. Test invalid, stale, frozen, missing and valid samples, malformed inputs, and verify packet hashes, timestamps and metadata on local originals.
- [ ] 1.2 Implement two-way keyframe-aligned local video split. Test input limits, missing keyframes and audio alignment. Verify both parts with Android and compare packet counts.

## 2. User flow

- [ ] 2.1 Add the localized video picker, explicit location and split actions, cancellation and pending storage cleanup. Check user-visible success, invalid inputs and cancellation on Android.
- [ ] 2.2 Run bash tools/build-debug.sh and strict OpenSpec validation. Verify all six locales and remove test files. Leave Google Photos private import to the user.
