# main-screen-structure Specification

## Purpose

Keeps the main screen's launch, idle-gating, teardown, persistence and protocol behavior fixed while its responsibilities are separated into units that later changes can edit independently.

## Requirements

### Requirement: Launch extras keep their meaning
The main screen SHALL interpret launch intents exactly as before the split: a shortcut camera address, and the debug extras `pin`, `nojoin`, `nowriterefresh`, `pageforce`, `pagesize`, `pageauto`, `autoscan`, `wifi` (with `ssid` and `pass`) and `offload` (with `pick`). The intent read at each decision point SHALL be the current intent, so a shortcut delivered to a running screen takes effect.

#### Scenario: Special launch suppresses the first-run guide and appearance recreation
- **WHEN** the current intent carries a shortcut address, or `wifi`, `autoscan` or `offload` set to true
- **THEN** the launch counts as special, the first-run guide is not offered, and an appearance change does not recreate the screen

#### Scenario: Hook launch skips the initial dashboard render
- **WHEN** the intent has `autoscan`, `offload` or `wifi` set to true and no shortcut address
- **THEN** the launch counts as hook-driven and the screen does not render the idle dashboard before the hook acts

#### Scenario: Shortcut to a running screen
- **WHEN** a shortcut intent for camera X arrives while GPS sync is not locked
- **THEN** any live offload session is torn down, the selector is shown, and a scan starts that connects to X as soon as it advertises

#### Scenario: Shortcut while GPS sync is locked
- **WHEN** a shortcut intent arrives while GPS sync owns the camera link
- **THEN** the screen shows the "stop GPS sync before selecting" message and starts no scan

### Requirement: Idle gating conditions are preserved
Appearance recreation, the first-run guide offer and the camera wake offer SHALL each be blocked by exactly the same session activity as before the split. A condition that blocked one of them before SHALL still block it, and a condition that did not SHALL NOT start blocking it.

#### Scenario: Appearance recreation blocked
- **WHEN** any of these holds: a recreation is already under way, not resumed, finishing or destroyed, special launch, dashboard not visible, GPS locked, GPS permission pending, connecting, scan pending Bluetooth enable, scanning, download running, resume-after-rejoin pending, a datalink session held or still opening, Wi-Fi up, Wi-Fi joiner held, BLE client held, RTMP connecting or streaming
- **THEN** a saved appearance change does not recreate the screen and the user is told it applies later

#### Scenario: First-run guide blocked
- **WHEN** GPS is locked, a scan is running, connecting, downloading, Wi-Fi is up, a GPS permission or Bluetooth enable is pending, or RTMP is connecting or streaming
- **THEN** the first-run guide is not offered, and a held datalink or BLE client alone does not block it

#### Scenario: Wake offer blocked
- **WHEN** the screen is not resumed, the dashboard is hidden or locked, or connecting, Wi-Fi up, downloading, RTMP active, or scanning
- **THEN** the camera wake action is not offered

### Requirement: Session teardown resets the same state
Tearing down an offload session SHALL reset exactly the session flags it reset before the split, and SHALL leave the selected camera identity, saved-password fallback state, Wi-Fi bind failure, unreachable flag and test-hook values untouched.

#### Scenario: Flags reset on teardown
- **WHEN** a session is torn down after offload mode, trigger, connecting, Wi-Fi up, datalink started, rejoin count, resume-on-rejoin, pairing status, credentials-requested, activation state and seen-request set were all changed
- **THEN** they return to: offload mode off, not triggered, not connecting, Wi-Fi down, datalink not started, 0 rejoins, no resume, pairing status unknown, credentials not requested, activation unknown (-1), empty seen-request set

#### Scenario: Identity survives teardown
- **WHEN** a session is torn down
- **THEN** the camera SSID, password, brand, model, model id, address, WPA3-fallback flag, bind failure and unreachable flag keep their values until the next connect resets them

### Requirement: Rotation keeps the live session
A configuration change SHALL NOT recreate the main screen or disturb a live camera session. Only the gallery column count (3 portrait, 6 landscape) and the landscape-hidden status pill SHALL change.

#### Scenario: Rotate in the gallery
- **WHEN** the device rotates while the gallery is shown
- **THEN** the grid re-spans in place, the queue, scroll position and connection survive, and the manifest still declares the configuration changes the screen handles itself

### Requirement: Persisted data is unchanged
The split SHALL NOT rename, move or reinterpret any stored preference file or key, and SHALL NOT change any string resource or translation.

#### Scenario: Stored settings still read
- **WHEN** the app is upgraded from the pre-split build
- **THEN** saved cameras, per-camera Wi-Fi passwords (`pass_<mac>`), RTMP settings (`rtmp_*`), the Save logs flag, GPS rate, keep-awake, gestures, guide-seen version and launch-reconnect choices keep their values and meanings
- **AND** opening the gallery does not copy photos or videos automatically, even if automatic import was enabled before the upgrade

#### Scenario: No resource churn
- **WHEN** the change is reviewed
- **THEN** it contains no edit under `app/src/main/res/` and no edit to `AndroidManifest.xml`

### Requirement: Camera protocol behavior is untouched
The split SHALL NOT change any DUML or R-SDK byte sequence, command order, delay or retry, nor any HTTP request the app makes to the camera. Every delay, `postDelayed` interval and thread hand-off in the moved code SHALL keep its value and its thread.

#### Scenario: Protocol packages unchanged
- **WHEN** the change is diffed
- **THEN** there is no edit to main sources under `ble/`, `camera/`, `duml/`, `rsdk/`, `net/`, `stream/`, `drone/`, `dcf/` or `core/`

#### Scenario: Timings preserved
- **WHEN** the moved pairing, Wi-Fi join and scan code is inspected
- **THEN** the delays 100, 120, 900, 1400 and 4500 ms (pairing), 2500 and 5000 ms (pair retry), 1500 and 3000 ms (join), 1000 ms (keepalive), 500 and 300 ms (hook and shortcut launches), 400 ms (automatic paging) and the 4000 ms scan window are unchanged

### Requirement: Main-screen concerns live in separate files
Scan, camera list, BLE pairing, Wi-Fi/datalink join, gallery, download, RTMP, GPS sync, remote dashboard, wake and settings dialogs SHALL each be implemented in their own source file, and `MainActivity` SHALL only compose them and forward lifecycle, permission and intent events.

#### Scenario: Size bounds
- **WHEN** line counts are taken
- **THEN** `MainActivity.kt` is at most 600 lines and no file under `ui/main/` exceeds 700 lines

#### Scenario: Single owner per polish seam
- **WHEN** the sources are searched
- **THEN** the scan window constant and scan hint text are defined only in the scan unit; the not-in-range toast only in the row-guard unit; the download result text only in the download unit; and the dashboard unsupported-camera toast only in the dashboard unit

#### Scenario: One owner per shared state
- **WHEN** a state field is read by several units
- **THEN** it is declared in exactly one unit and the others reach it through a read-only interface or an explicit callback, not by sharing the Activity
