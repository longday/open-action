## 1. Download synchronization

- [x] 1.1 Reproduce on a saved Action 6 original and align downloaded audio to the video sync frame.
- [x] 1.2 Verify intermediate, exact and zero starts by packet hashes and timestamps on Samsung. Run debug checks and remove private fixtures.
- [x] 1.3 Guard the shared seek against lost early audio with JVM coverage for between-frame, exact and zero marks. Verify the independent-track regression fails.
