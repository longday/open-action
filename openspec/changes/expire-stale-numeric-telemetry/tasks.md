# Tasks

## 1. Numeric freshness

- [x] 1.1 Separate numeric freshness from mode reports and accepted writes. Align reminder and display freshness without extending control readiness. Test the deadline, one missed reply, silence, repeated reports, two peers, obsolete generations and restoration. Correct the overbroad Action 6 protocol comment.
- [x] 1.2 Schedule expiry in the service even without a new callback. Clear recording, pre-recording, timers and stale measurements on all surfaces, preserving independent mode and history. Verify teardown and unchanged disconnect handling.

## 2. Verification

- [x] 2.1 Run focused unit tests, debug assembly and lint. Repeat the controlled Android cases for partial updates, total silence, background return and restored reports. Check both the remote and saved camera surfaces and post results to #5.
- [ ] 2.2 Compare live Action 6 report intervals and screen behavior during physical loss and recovery, including reminders in #14. Keep the original HyperOS case separate.
