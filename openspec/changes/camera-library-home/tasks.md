# Tasks

## 1. Library and navigation

- [x] 1.1 Separate the home, settings and addressed remote destinations in MainActivity and the dashboard. Test normal launch, launch reconnect, shortcuts, recreation and Back without disconnect or duplicate starts.
- [x] 1.2 Move global options and help to App settings and keep phone battery, tilt and GPS on the remote. Verify persistence, appearance recreation, touch lock and first-use guidance in both themes.
- [x] 1.3 Add header discovery and pull-to-refresh. Test the empty library, repeated pulls, blocked scanning, permission return, no results and adding a nearby device. Update the discovery instructions in REVIEW-ACTION-6.md.

## 2. Per-camera cards

- [x] 2.1 Build full-width cards with local name, availability, launch indicator, charge, free space, mode, format, measurement times and menu. Test two addresses, missing data, stale fields after partial reconnect, reordering, forgetting and restart.
- [x] 2.2 Route battery and storage details by tapped address. Verify both histories for an offline camera while another is selected and confirm no connection attempt or peer switch.
- [x] 2.3 Add explicit Remote and Files actions, navigation indicators and camera-specific accessibility labels. Verify all six locales with lint and inspect narrow layouts with long names and enlarged text.

- [x] 2.4 Make connection state prominent without relying on a dot or color. Compact launch opt-in and retry into labeled icons, retain discovery feedback and verify active, offline and transitional cards in both themes, with enlarged text and accessibility labels.
- [x] 2.5 Show a single last connection time on offline cards, falling back to a labeled last reading for legacy data. Verify gallery and remote timestamps, partial readings, per-value tooltips and compact photo/video counts.
## 3. Addressed connection flows

- [x] 3.1 Select or start the intended remote without binding controls to the previous peer. Test unsupported cameras, the peer limit, delayed selection, capture protections and Back during recording with simulated status.
- [x] 3.2 Route Files directly through matching discovery and the existing guarded Wi-Fi flow. Test duplicate names, wrong-first and repeated hits, timeout, Bluetooth and permission recovery, cancellation, removal and replacement. Verify no automatic copy or silent disconnect. Update the manual download path in README.md.
- [x] 3.3 Preserve access to existing secondary camera actions. Verify active remote, streaming and transfer guards, gallery Back and interrupted download recovery without falling through to the picker.

## 4. Integration verification

- [x] 4.1 Run affected JVM tests, :app:lintDebug and :app:assembleDebug. Verify the changed OpenSpec delta with strict validation.
- [x] 4.2 Manual check on Pixel: compare empty, single and two-camera layouts, settings, large text, rotation, refresh, recording and lock. Verify card actions stay with their camera after sorting.
- [x] 4.3 Manual check on Samsung and Action 6: enter Remote, inspect readings, return without disconnecting, check the busy explanation, release the link explicitly and open Files without choosing the camera again. Verify gallery contents, no automatic copies and restore test preferences.
- [x] 4.4 Verify that battery and storage history distinguish past dates from today on Android, including empty periods and switching sources.
- [x] 4.5 Check two saved cameras on Android with synthetic telemetry: restart, reorder, open each history, refresh battery alone, switch appearance, forget one camera and verify the other after restart. Keep physical reconnect separate.
- [x] 4.6 Mark historical battery and storage on partially refreshed connected cards without relying on color. Verify unchanged cards and tooltips across local midnight, including a simulated day change on Android.

## 5. Foreground auto-connect

- [x] 5.1 Connect opted-in cameras on appearance, pause during competing work, preserve opt-in on both stop paths and update all locales. Test presence, interruptions and re-entry.
- [x] 5.2 Verify the debug build and strict delta. Check idle library auto-connect, explicit disconnect and competing actions on Samsung.
- [x] 5.3 Place Files on the left and Remote on the right in a 1:3 ratio. Pack live and historical readings into shared rows without losing timestamps. Check the rendered card and both actions.
- [x] 5.4 Show elapsed time for each connection state on its status strip. Check independent clocks, transitions, telemetry updates and returning from Remote.

## 6. Connection history

- [x] 6.1 Record confirmed remote intervals per address. Preserve prior battery data, exclude retries and bound interrupted sessions by the last checkpoint. Test range clipping, isolation and reconnects.
- [x] 6.2 Add a statistics action next to each timer. Show intervals, live state and total connected time across all five history windows in six locales. Check the dialog, battery and storage on Android.
- [x] 6.3 Share the connection strip with Remote. Check timer continuity, camera-specific history, touch lock and shutter placement.

## 7. Offline Remote and recording GPS

- [x] 7.1 Preserve the open camera across sleep, link loss and recreation. Block other peers' telemetry and commands. Allow manual retry and scoped auto-connect.
- [x] 7.2 Show the selected camera's outgoing position, horizontal accuracy and fix age during recording only. Clear failed or expired writes and keep coordinates out of logs.
- [x] 7.3 Align Back, camera name and lock, and place connection status immediately above the battery tiles.
- [x] 7.4 Recover when the status feed is silent and Android persistently rejects subscription writes without a disconnect callback.
- [x] 7.5 Show displacement in metres from the first sent fix of each observed recording, excluding unknown starts.
- [x] 7.6 Keep a continuous filtered scan on offline Remote. Connect on first eligible sighting, preserve manual holds, and verify transitions to background, active link and the periodic library watch.
- [x] 7.7 Suppress automatic approval loops and describe the current automatic connection menu in Quick guide.

## 8. Clearer cards and charts

- [x] 8.1 Reduce the connection strip to the state and an arrow. Move the elapsed time and Disconnect to the connection details. Check both on an emulator.
- [x] 8.2 Redraw the charge, free space and connection history with axes, periods as buttons and values under the finger. Test the axis steps. Check seeded data on an emulator.
- [x] 8.3 Offer viewing and export behind Files. Explain the video tools before the video is picked. Add a link to the project page.
- [x] 8.4 Move auto-connect to the connection details and add opening Remote at launch. Check launch, Back and return from the background on an emulator.
- [ ] 8.5 Check the charts, Disconnect and Files with Action 6.
- [x] 8.6 Mark both launch options inside the connection strip and with the same icons at their switches. Check light and dark themes on an emulator.
- [x] 8.7 Put the strip first on Remote, offer removal for connected cameras and remove the older camera list with its lock banner, swipe tiles and dialogs. Check removal while connecting on an emulator.
