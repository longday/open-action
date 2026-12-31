# Spec Delta

## Purpose

Help users identify a camera, inspect its last measurements and enter its remote or manual file browser without selecting it twice.

## ADDED Requirements

### Requirement: Camera library home
The ordinary launch screen SHALL show My cameras, Add, a vertical list of full-width camera cards, an App settings entry and a link to the project page. It MUST NOT display disconnected remote tools, duplicate battery tiles or a global Files picker.

#### Scenario: Launch with saved cameras
- **WHEN** the user launches normally with two saved cameras
- **THEN** both appear in saved order with distinct Remote and Files buttons and an accessible overflow menu on each
- **AND** launch reconnect can run without replacing the library or changing card order

#### Scenario: Add or refresh cameras
- **WHEN** the user taps Add, including with an empty library, or pulls down at the top of the library
- **THEN** permitted discovery shows progress, nearby results and actionable empty, permission or Bluetooth feedback
- **AND** repeated refresh does not start overlapping scans or discard saved cards
- **AND** new cameras can be onboarded with the existing consent flow

### Requirement: Measurements belong to the card
Each saved card SHALL show its local name, connection status with text and an icon, availability, icons in the connection strip for enabled auto-connect and opening Remote at launch, prominent charge and free SD space, and available mode and capture format. Historical values MUST retain individual observation times in tooltips and accessible descriptions rather than repeating times on the card. Battery and storage SHALL have separate discoverable history actions.

#### Scenario: Offline camera with cached readings
- **WHEN** a saved camera is offline
- **THEN** the card shows one last confirmed connection time if known, otherwise the latest available reading time labeled as such
- **AND** failed attempts do not advance either time and missing times are omitted
- **AND** compact photo and video counters have distinct icons and accessible labels
- **AND** an unchanged card and its tooltips include the previous date after local midnight without waiting for new telemetry

#### Scenario: Connection changes
- **WHEN** a camera connects, stops answering or disconnects
- **THEN** its card keeps the same rows and the same indicators in the same places
- **AND** values that are no longer live stay at their last reading and become muted
- **AND** availability, retry and wake use the existing lines instead of adding rows
- **AND** the remote screen also keeps the last battery and storage readings, muted

#### Scenario: Card keeps its size
- **WHEN** a camera connects, reconnects, disconnects or changes its availability
- **THEN** its card and the controls around it keep their size and position
- **AND** a longer state name gets smaller instead of taking another line
- **AND** the stop action for an unknown recording state appears in its own slot beside the shutter

#### Scenario: Camera is switched off with its button
- **WHEN** the camera reports switching off, or keeps the Bluetooth link but leaves three consecutive status requests unanswered
- **THEN** the app closes the link at once, stops sending GPS and shows the camera as not connected
- **AND** the connection strip, readings and controls change together

#### Scenario: Camera is switched on again
- **WHEN** an opted-in camera that was switched off is in range while its library or offline Remote is visible and idle
- **THEN** the app SHALL check with short connections whether it answers, because advertisements look the same on and off
- **AND** the camera stays shown as not connected during these checks, and checks become rarer while it stays silent
- **AND** the first answer starts the normal connection without user action
- **AND** a camera the user disconnected SHALL NOT be checked

#### Scenario: Automatic connection to a switched-off camera
- **WHEN** an automatic connection to a previously connected camera gets no answer within 10 seconds
- **THEN** the app shows it as not connected and continues with these checks

#### Scenario: Observe connection duration
- **WHEN** a card reports a connection state
- **THEN** its status strip shows the state and an arrow, and opens the connection details
- **AND** the details show how long an active or starting connection has lasted, and only a state transition resets that time

#### Scenario: See that a camera records
- **WHEN** a connected camera, selected or not, reports that it records
- **THEN** its card shows a recording icon beside the camera name, without changing the size or position of anything else
- **AND** the icon disappears when the camera stops recording, its recording state becomes unknown or the link is lost

#### Scenario: Follow the connection on Remote
- **WHEN** the user opens Remote for a camera
- **THEN** the same connection strip SHALL appear first, directly below the header and above the recording controls
- **AND** the camera name, Back and lock controls SHALL be vertically centered on one row
- **AND** the history action SHALL respect the remote touch lock and show only the selected camera's sessions

#### Scenario: Inspect connection history
- **WHEN** the user taps the connection strip of a camera
- **THEN** the library SHALL show that camera's confirmed remote sessions, their start, end or ongoing state and duration, and total time within the selected battery-history period
- **AND** a reconnect starts a separate session, excluding the gap
- **AND** sessions survive restart without counting time after the last recorded observation of an interrupted session
- **AND** opening history does not connect to or select another camera
- **AND** while a connection exists or is being made, Disconnect in the same place ends it for that camera only

#### Scenario: Set up the launch
- **WHEN** the user opens the connection details of a saved camera that supports Remote
- **THEN** they contain switches for auto-connect and for opening its Remote at launch
- **AND** at most two cameras auto-connect and at most one opens its Remote
- **AND** a new start opens that Remote at once, even while the camera is off, unless another action asked for the camera
- **AND** Back shows the library, which stays until the user opens a camera or starts the app again

#### Scenario: Read a history chart
- **WHEN** the user opens the history of charge, free space or connections
- **THEN** it shows the latest value and its change or the connected time, a chart with labeled time and value axes, and all five periods
- **AND** a touch on a charge or space chart shows the measurement at that time
- **AND** a period without measurements between two sessions looks different from measured values
- **AND** a week of connections shows one row per day

#### Scenario: Reach primary controls with the right thumb
- **WHEN** the library displays a camera card
- **THEN** Files occupies the left quarter and Remote the right three quarters of the available button width
- **AND** secondary readings share rows where space permits, with historical values individually identified

#### Scenario: One camera reconnects with incomplete data
- **WHEN** only the battery reading is refreshed after reconnect
- **THEN** the old storage and format retain their original timestamps and historical styling
- **AND** historical values are muted without extra icons or rows
- **AND** missing measurements never become zero, live recording state or a running timer
- **AND** a camera without readings shows no data rather than another camera's measurements

#### Scenario: Inspect and manage an offline camera
- **WHEN** the user taps battery or storage on a saved camera while another remote is selected
- **THEN** the corresponding history opens for the tapped camera without connecting or switching the remote
- **AND** the latest reading shows local time for today and local date plus time for earlier days
- **AND** the menu offers applicable rename, ordering and wake actions without requiring a long press
- **AND** removal is offered for every saved camera, connected or not

### Requirement: Addressed camera actions
Remote and Files MUST address the chosen camera by identity, not by display name, list position or scan result order. Opening a card action MUST NOT start a capture, automatic download or implicit disconnect.

#### Scenario: Open a remote
- **WHEN** the user taps Remote on an eligible card
- **THEN** the app selects or connects that camera and shows the remote, including phone battery, tilt and GPS controls when applicable
- **AND** controls never target a different camera during connection or failure
- **AND** Back returns to the library without stopping the active session or disabling launch reconnect

#### Scenario: Stay with the open camera
- **WHEN** an open remote loses its link, including after Sleep or Disconnect
- **THEN** it SHALL retain that camera across recreation until the user leaves, show its offline state and history, and allow manual retry
- **AND** the screen SHALL keep its shape: recording panel, capture settings and actions stay in place, unavailable actions are blocked, and the last readings and sent position are shown dimmed
- **AND** a link lost while recording SHALL keep the last timer dimmed, without claiming that the camera still records
- **AND** it SHALL NOT show another camera's live data or direct actions to another camera
- **AND** when idle it SHALL reconnect only the displayed opted-in camera on appearance, respecting deliberate stops

#### Scenario: Inspect outgoing GPS
- **WHEN** the displayed camera is connected, whether or not it records
- **THEN** its recording panel SHALL show only the position and horizontal accuracy from its last successful Bluetooth write
- **AND** without a current position the last one shown for this camera SHALL stay dimmed and SHALL NOT be stored, missing measured accuracy SHALL NOT be presented as a measurement, and coordinates SHALL NOT be logged

#### Scenario: Browse files directly
- **WHEN** the user taps Files, picks viewing if the camera also supports export, and the link is available
- **THEN** the app locates only that camera, preserves pairing and Wi-Fi consent and opens its gallery without another camera picker
- **AND** Back from the gallery returns to the library, respecting transfer safeguards

#### Scenario: Busy, unavailable or cancelled
- **WHEN** the requested action is unsupported, a session owns the link, or the requested camera cannot be found
- **THEN** the app explains the reason and offers the applicable recovery without selecting another camera or interrupting the existing session
- **WHEN** the user cancels or supersedes a pending request
- **THEN** a late result cannot start that request

### Requirement: Connect on appearance
My cameras SHALL automatically connect a saved, opted-in camera on a fresh advertisement while the library is foreground and idle, without opening the remote.

#### Scenario: Camera appears later
- **WHEN** the camera becomes available after app launch
- **THEN** periodic discovery connects it without user action
- **AND** discovery pauses outside the library and offline Remote, in the background, during manual scans, active connections, Files, transfers or streaming

#### Scenario: Returning from the background
- **WHEN** the activity returns to an idle library or offline Remote
- **THEN** it immediately resumes discovery and connects on a fresh sighting without waiting out the window once all targets have appeared
- **AND** it respects manual disconnect and approval holds, leaves active connections alone and never replays the initial launch request

#### Scenario: Waiting inside Remote
- **WHEN** an opted-in camera is offline and its Remote is visible and idle
- **THEN** the app SHALL scan continuously for that address and stop scanning on the first eligible advertisement before starting a connection
- **AND** consecutive absence windows after a manual stop SHALL NOT restart the radio
- **AND** returning to My cameras SHALL restore periodic scanning even when the address set is unchanged

#### Scenario: Camera approval denied or expired
- **WHEN** a camera refuses the Remote handshake or its approval deadline expires
- **THEN** the app SHALL stop retrying that camera until manual retry or return after three consecutive absence windows
- **AND** other cameras SHALL remain eligible

#### Scenario: Deliberate stop
- **WHEN** the user disconnects one camera or stops the service
- **THEN** the affected cameras stay opted in but MUST NOT reconnect while continuously present
- **AND** a fresh sighting after three consecutive successful windows without that camera reconnects it
- **AND** explicit manual connection remains available

### Requirement: Separate app settings
App settings SHALL be a separate screen for keep-awake, gestures, log saving, appearance and help. Navigation and detail actions SHALL be visibly indicated and accessible in all supported locales.

#### Scenario: Return from settings
- **WHEN** the user changes a preference and returns with Back
- **THEN** the library is restored and preferences persist across recreation without launching another connection
- **AND** settings do not offer automatic import

### Requirement: The camera's Wi-Fi name and password can be changed
For models where the command was checked, the overflow menu SHALL offer a new name and a new password for the network that the camera itself creates, separate from the name on the card. The app SHALL report success only after the camera returns the new value, and MUST NOT write the password to logs.

#### Scenario: Wi-Fi is renamed while Remote is connected
- **WHEN** the user saves a new network name and no camera records, streams or transfers
- **THEN** Remote disconnects, the camera takes the name over Bluetooth, and Remote connects again
- **AND** the card name chosen by the user, the saved password and the connection order stay the same

#### Scenario: Password is changed
- **WHEN** the camera returns the new password
- **THEN** the app keeps it for the next Files and export connection

#### Scenario: The new value cannot be confirmed
- **WHEN** the connection ends after the command and before the camera returns the value
- **THEN** the app keeps the old one, says that the new one is not confirmed and tells the user where to check it on the camera
