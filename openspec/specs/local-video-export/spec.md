# local-video-export Specification

## Purpose

Prepare local camera videos for a photo library without changing the original or connecting to a camera.

## Requirements

### Requirement: Explicit local export
The user SHALL select an MP4 through the system picker and explicitly choose a processing operation. The app MUST NOT upload media, initiate camera operations, log coordinates or replace the source. Outputs SHALL be new files in Movies/Open Action and failed or cancelled exports MUST discard pending outputs.

#### Scenario: Cancel or fail
- **WHEN** selection is cancelled, the input is unreadable or output storage fails
- **THEN** no partial result is presented as successful and the original remains intact

### Requirement: Location copy
The app SHALL warn that location becomes visible to other apps and export an ISO 6709 location copy using the first valid fresh timed Action 6 point. It MUST retain the original timestamps, audio, video and complete timed tracks without re-encoding.

#### Scenario: Missing or stale track
- **WHEN** coordinates are absent or invalid, or their clock cannot be verified against recording time and sample progression
- **THEN** explain why no location copy was created without guessing a position

#### Scenario: Valid track
- **WHEN** the user requests a location copy from a synchronized track
- **THEN** a separate MP4 contains the first qualifying location and unchanged original media packets

### Requirement: Keyframe split
The user SHALL choose a split position in seconds. The app SHALL explain keyframe alignment and the exclusion of telemetry before exporting two playable audio/video parts, preserving orientation without re-encoding.

#### Scenario: Valid split
- **WHEN** the position has a usable interior video keyframe at or after it
- **THEN** the parts split at that keyframe without duplicated or lost media samples and report the actual position

#### Scenario: Invalid split
- **WHEN** the position is outside the clip or no suitable keyframe exists
- **THEN** no partial result is published and the user can choose another position
