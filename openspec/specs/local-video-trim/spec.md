# local-video-trim Specification

## Purpose

Save one portion of a downloaded MP4 while leaving its original on the phone.

## Requirements

### Requirement: Local trim
Video tools SHALL accept a start and optional end in seconds. Before saving, it SHALL explain that cuts expand to keyframes and omit telemetry. It SHALL preserve orientation, audio and video without re-encoding, publish one new file in Movies/Open Action, and report the actual interval.

#### Scenario: Interior marks
- **WHEN** a user saves a valid interval between keyframes
- **THEN** the copy starts at the preceding sync frame and ends before the first sync frame at or beyond the end mark, or at EOF if none exists

#### Scenario: Open end
- **WHEN** the end is blank
- **THEN** the clip includes the remainder of the video

#### Scenario: Invalid, failed or cancelled trim
- **WHEN** marks are out of bounds, empty or reversed, or processing fails or is cancelled
- **THEN** no partial clip is published and the original is unchanged
