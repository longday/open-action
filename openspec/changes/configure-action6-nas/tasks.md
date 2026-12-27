# Tasks

## 1. Camera interface and offline proof

- [x] 1.1 Establish the Action 6 camera-side Wi-Fi scan, join and status interface. Record verified request and response semantics in the protocol map and test success, rejection and timeouts with sanitized fixtures.
- [ ] 1.2 Establish the NAS destination, disabled automatic backup and selected-file request formats. Verify against known camera responses and cover the distinction between an accepted task and completed media in JVM tests.
- [ ] 1.3 On a paired Action 6 without an existing NAS profile, prove local setup and single-file submission without Mimo or WAN. Record the offline result in #15 and identify any unmet service prerequisite without reusing vendor credentials.

## 2. Android receiver (independent of camera command discovery)

- [x] 2.1 Qualify and pin an Android-compatible SMB server. Verify packaging, supported ABIs, license compatibility and TCP 445 binding as the installed app without root or a shell listener.
- [x] 2.2 Restrict authenticated access to a single LAN address and session staging root. Verify signed read/write, failed guest and expired-session access, path confinement and no credential logging with an isolated client.
- [x] 2.3 Tie the listener to a foreground transfer with a stop action. Test busy port, network loss, insufficient space, cancellation and successful shutdown; confirm no listener remains.
- [x] 2.4 Reconcile finalized files with the selection and publish originals to Prepare. Test full-size partials, unexpected files, companion LRF, duplicate completion, interrupted batches and retry without overwriting existing media.

## 3. Open Action integration

- [ ] 3.1 Implement setup and submission on the paired camera session using the verified interface. Test fresh scans after timeout, stale callbacks, refusal, backup disabled and exactly one submission for a confirmed selection.
- [x] 3.2 Coordinate camera AP release, LAN return, current receiver address and camera Wi-Fi selection. Test changed addresses, missing LAN and receiver startup failure before any job is sent.
- [ ] 3.3 Add localized NAS setup and delivery actions in Files, including trusted-network disclosure, step progress, interruption and retry. Check the actual UI on Samsung, verify resource parity and document the offline workflow and limitations.
- [x] 3.4 Keep the direct download action separate. Run the affected networking, Files, download recovery and Prepare tests and confirm an ordinary download opens no SMB listener.

## 4. Hardware acceptance

- [ ] 4.1 Use only Open Action and Action 6 on an isolated LAN without internet, Mimo, a computer or ADB in the transfer path. Verify setup alone sends nothing, select one clip, compare the final MP4 SHA-256 with the original and confirm the LRF is not a second import.
- [ ] 4.2 Interrupt a multi-recording transfer, verify earlier results survive and partials remain unpublished, then retry. Confirm the camera originals remain, auto backup stays off, the listener closes and Prepare opens the completed recording. Record sanitized outcomes in #15.
