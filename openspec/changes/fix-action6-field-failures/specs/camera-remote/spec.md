# Spec Delta

## Purpose

Show trustworthy capture parameters and readable remote controls across supported languages.

## ADDED Requirements

### Requirement: Current capture resolution
The remote SHALL retain a confirmed resolution for a compatible partial update of the same camera, session and shooting configuration. New explicit settings take precedence. It MUST NOT infer resolution from frame rate alone.

#### Scenario: Partial video update
- **WHEN** the camera reports 4K48 HS and then only 48 fps and HS for that configuration
- **THEN** the dashboard still identifies 4K, 48 fps and HS without repeating fields

#### Scenario: Source changes
- **WHEN** the session, camera or shooting configuration changes, or a new resolution arrives
- **THEN** old details are discarded and only currently supported information is shown

### Requirement: Readable localized dashboard
The dashboard SHALL display complete control labels in supported locales without obscuring actions or reducing touch targets.

#### Scenario: Long labels on a narrow phone
- **WHEN** the dashboard is displayed in Russian or German at 360 dp width and after rotation, at normal and enlarged font size
- **THEN** controls and status labels remain readable without clipping or overlap, and all actions remain reachable
