# download-trim-sync Specification

## Purpose

Keep audio aligned with the first video frame of a trimmed camera download.

## Requirements

### Requirement: Aligned stream copy
A trimmed download SHALL use the actual starting video sync frame as the common origin and preserve the relative timing of retained audio and video packets without re-encoding.

#### Scenario: Start between sync frames
- **WHEN** the requested start falls between two keyframes
- **THEN** sound from the preceding keyframe up to the mark is retained, starting with the first audio packet at or after that keyframe

#### Scenario: Exact start
- **WHEN** the start is zero or exactly a sync frame
- **THEN** the clip starts there without introducing an audio gap or a preceding GOP
