# prepared-media Specification

## Purpose

Prepare camera media for a chosen photo library without modifying original recordings.

## Requirements

### Requirement: Explicit preparation and folder delivery
The app SHALL offer to download selected originals, optionally trim or split MP4 video without re-encoding and export results to a user-selected folder. It MUST preserve originals, warn about location visibility and never initiate cloud uploads.

#### Scenario: Successful delivery
- **WHEN** the user prepares selected files and chooses a writable folder
- **THEN** new outputs appear there, audio stays synchronized and non-video files are unchanged

#### Scenario: Interrupted delivery
- **WHEN** the user cancels or writing fails
- **THEN** no partial file is reported successful and existing files remain untouched

### Requirement: Independent GPS metadata
Each supported MP4 result SHALL use a position inside its actual playback interval for both Keys and UserData GPSCoordinates, rounded to five decimal places and with an altitude. The GPS clock alone SHALL decide whether a position is live: the camera's own clock can be hours off.

#### Scenario: Delayed fix
- **WHEN** initial positions are missing, invalid or frozen before reliable GPS starts
- **THEN** search beyond the initial frames and use the first position after the GPS clock moves on

#### Scenario: No reception
- **WHEN** the GPS clock stands still for the whole part
- **THEN** use the last position the camera knew

#### Scenario: Missing fix
- **WHEN** a part has no position at all
- **THEN** save the playable part without a fabricated tag, report missing GPS and never borrow another part's location
