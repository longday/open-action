# Spec Delta

## Purpose

Let users distinguish recently imported originals and inspect the settings recorded for each file.

## ADDED Requirements

### Requirement: Session completion mark
Files SHALL show a distinct accessible completion mark only for an original successfully saved during the current gallery session. It MUST not infer success from selection, a saved trim, an older copy, a preview or a pending write.

#### Scenario: Partial batch success
- **WHEN** one original finishes and another fails or is cancelled
- **THEN** only the successful original carries a completion mark, regardless of subsequent selection changes

#### Scenario: View reuse and session boundary
- **WHEN** the user scrolls, filters, pages or returns from preview
- **THEN** the mark follows the original and never leaks onto recycled cells or another burst member
- **AND** a fresh session after leaving the camera or relaunching starts without old marks

### Requirement: Per-file shooting settings
Media preview SHALL show available ISO, shutter time, EV, aperture and focal length for the selected file using localized units. It MUST NOT substitute current camera settings or invent missing values.

#### Scenario: Still with embedded metadata
- **WHEN** a still header already read for preview contains exposure metadata
- **THEN** the app displays valid values without another request and distinguishes zero EV from missing EV

#### Scenario: Video or aircraft file
- **WHEN** the owner opens a video or aircraft item
- **THEN** the app uses bounded reads of verified metadata sources, not a full original download just to obtain settings

#### Scenario: Invalid or late metadata
- **WHEN** metadata is malformed, unavailable or arrives after navigation
- **THEN** preview remains usable and no stale or invalid settings appear on the current file
