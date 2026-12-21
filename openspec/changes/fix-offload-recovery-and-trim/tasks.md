# Tasks

## 1. Camera network recovery

- [x] 1.1 Gate rejoin on radio readiness and bound recovery in the current connection generation. Test delayed enable, timeout, cancellation and stale callbacks in JVM tests.
- [x] 1.2 Restore the same camera's AP and usable media link without rebuilding the queue. Exercise two drops, both worker exit orders, manual retry and single publication with DownloadRecovery and HTTP range tests.

## 2. Preview controls

- [x] 2.1 Separate the trim marks from transport controls in the preview. Check that both targets retain at least 48 dp after either mark and that rotation keeps the selected range.

## 3. Saved video identity

- [x] 3.1 Reuse accessible completed full videos across Android collision renames, sharing the lookup between gallery, download and share. Test numbered names, deleted and pending rows, wrong folder, trims, similar names and size mismatch.

## 4. Connected remote

- [x] 4.1 Put the shutter and frequent shooting actions before telemetry and occasional tools, move Disconnect to the end, and keep discovery usable. Inspect portrait and landscape layouts, including an unknown recording state, and run remote control and gesture tests.
- [x] 4.2 Compact the lock into a 48 dp header target. Verify localized accessible labels, visible unlock guidance and locked command rejection in both themes.
- [x] 4.3 Move history and mode selection onto visibly actionable battery and Capture Settings tiles, without duplicate buttons. Verify locked, available and unavailable actions.
- [x] 4.4 Replace the modal remote settings with inline keep-awake and gesture toggles and a separate appearance action. Verify immediate persistence, lock behavior and no loss on theme navigation.
- [x] 4.5 Distinguish confirmed recording with a prominent status and camera timer beside the fixed-position shutter, retain highlight and useful readouts, hide unavailable edits, and verify idle, active, unknown and locked presentations.
- [x] 4.6 Center the shutter in the connected viewport. Measure both axes before and during recording, with unknown status and touch lock, in portrait and landscape with default and enlarged text.
- [x] 4.7 Rename a saved camera locally. Check cancellation, blank input, rescan, relaunch, title, file selector, history, shortcut and reset without changing device identity.
- [x] 4.8 Expose Sleep camera separately from Quick Switch. Check cancellation, lock, recording, pre-recording and stale targets.
- [x] 4.9 Show the launch selection on the matching saved card. Verify immediate changes, cold launch and removal.
- [x] 4.10 Show selected-camera SD statistics from real telemetry. Verify no data, one sample, changing space, period selection, source isolation and lock.
- [x] 4.11 Use full-width cards with a visible menu and consistent navigation indicators. Verify locked and recording states.
- [x] 4.12 Keep dated measurements per camera and show current versus historical fields. Check two cameras, disconnect, restart, missing data, partial reconnect and forgetting.
- [x] 4.13 Remove automatic photo import, keep manual downloads, and record future transfer modes and video preparation in the backlog. Verify upgrading with the old option enabled.

## 5. Integration

- [x] 5.1 Validate the change with strict OpenSpec validation, assembleDebug, lintDebug and the affected JVM test files. Verify both Android orientations with normal and enlarged text.

## Manual hardware checks

- With the user's permission interrupt one full download twice. Confirm automatic recovery with no tap, one published file and a matching SHA-256. Repeat the download after reopening and check that no new row appears.
- Queue 0:08–0:13 entirely in portrait on Samsung. Check both controls remain usable and the fragment decodes.
- Check the connected Action 6 remote without triggering capture. Verify the shutter is immediately visible and disconnect remains at the end of the scrollable controls. Restore the phone settings.
