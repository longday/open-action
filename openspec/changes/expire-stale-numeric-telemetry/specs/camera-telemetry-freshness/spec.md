# Spec Delta

## Purpose

Prevent old recording and storage observations from looking current when the remote receives only partial updates or no replies.

## ADDED Requirements

### Requirement: Expire recording confirmation independently of mode
The app SHALL stop presenting recording, pre-recording and elapsed time as known when the active camera no longer confirms them within the numeric freshness window. It SHALL retain independently reported mode information and distinguish unknown recording from stopped recording.

#### Scenario: Mode-only updates
- **WHEN** the camera continues sending its mode but the last numeric observation expires
- **THEN** the remote and notification show unknown recording status, the timer disappears and no shutter command is issued

#### Scenario: No new data
- **WHEN** the last numeric observation expires with no new callbacks, even if outgoing requests were accepted
- **THEN** the state expires without waiting for another packet and stale measurements are not reported as live on return from Home

#### Scenario: One delayed response
- **WHEN** a single missed poll delays the next numeric report within the freshness window
- **THEN** the recording indication does not flicker or restart its reminder schedule

### Requirement: Recover per-camera observations safely
The app SHALL distinguish a live link from live battery and storage readings. A missing update alone MUST NOT authorize a command, simulate a link loss or cause a forced reconnect.

#### Scenario: Historical measurements
- **WHEN** numeric readings expire for one camera
- **THEN** battery and storage values are shown as historical with their observation times or as unavailable if absent, without affecting other cameras

#### Scenario: Reports resume
- **WHEN** a current link supplies a new recording report after expiry
- **THEN** the remote and notification reflect it without reconnecting, and only measurements actually supplied become live
