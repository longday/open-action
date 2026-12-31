# app-identity Specification

## Purpose

Give Open Action one product identity while keeping installed users’ preferences and media intact.

## Requirements

### Requirement: Open Action identity
The app SHALL use the Open Action name and io.longday.openaction namespace while retaining the installed application ID. New logs and media SHALL use Open Action names.

#### Scenario: Fresh install
- **WHEN** a user saves logs, downloads files or captures a frame
- **THEN** logs use the open_action prefix and new media uses Open Action folders

### Requirement: Update continuity
Updates SHALL retain settings, saved cameras, transfer state and access to previously downloaded originals without moving them.

#### Scenario: Existing installation
- **WHEN** the updated app starts twice
- **THEN** camera identities and settings remain available, and old downloads still count as saved without matching unrelated folders
