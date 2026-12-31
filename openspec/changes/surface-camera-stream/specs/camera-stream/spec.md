# Spec Delta

## Purpose

Let users find, configure and control a livestream without hunting through secondary connection options.

## ADDED Requirements

### Requirement: Camera card action hierarchy
A stream-capable saved camera SHALL show Files above Stream on the left and one Remote button on the right spanning both rows. Remote MUST take three quarters of the action width excluding the gap. Unsupported cameras SHALL keep the single Files and Remote row.

#### Scenario: Supported camera is not nearby
- **WHEN** the user opens Stream before the camera is detected
- **THEN** the screen identifies that camera, explains the missing connection and offers discovery without starting a stream or selecting another camera

#### Scenario: Camera does not support streaming
- **WHEN** the library renders an unsupported model
- **THEN** neither a Stream action nor an empty second row is present

### Requirement: Explicit stream controls
The app SHALL offer one dashboard-style screen from the card and the discovery shortcut. It MUST preserve existing stream options, explain link restrictions and expose Start, Cancel during setup and Stop while live. Opening the screen or tapping status MUST NOT start or stop a session.

#### Scenario: Link already in use
- **WHEN** a competing session holds the link
- **THEN** the screen explains why Start is unavailable without ending that session

#### Scenario: Leave and return
- **WHEN** the user goes back while connecting or live
- **THEN** the owning card shows the current state and reopens the same session without exposing passwords or stream keys or starting a second connection

#### Scenario: Failed start or lost connection
- **WHEN** a stream fails to start or the active link drops
- **THEN** the screen retains the reason and settings, clears the live indication and allows retry after rediscovery

#### Scenario: Explicit cancellation or stop
- **WHEN** the user cancels setup or stops a live session
- **THEN** the app releases the session, clears its status and resumes camera discovery

### Requirement: Live mark on the camera card
The card SHALL show a mark while this app's stream is live. While Remote is connected it SHALL also show a different mark when the camera reports live mode, because that alone does not prove that a stream is running. The connection strip and its details SHALL say that the camera is live while this app streams from it, instead of not connected.

#### Scenario: Stream of this app
- **WHEN** the stream goes live and later ends
- **THEN** the mark appears on the card of its camera and disappears

#### Scenario: Another app
- **WHEN** Remote is connected and the camera reports live mode
- **THEN** the card shows the mark of live mode

### Requirement: Camera state while live
While live, the stream screen SHALL show the charge, free space and length of the recording on the camera, taken only from messages the camera sends by itself. Free space SHALL come from the storage message when the camera sends no status message. A value that was not received MUST stay hidden. The app MUST NOT send requests for these values.

#### Scenario: Camera records during the stream
- **WHEN** the camera reports an active recording
- **THEN** the screen shows its length and removes it when the recording ends

#### Scenario: Camera reports only its charge
- **WHEN** no storage message arrives
- **THEN** the screen shows the charge alone
