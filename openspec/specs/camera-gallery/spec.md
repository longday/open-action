# camera-gallery Specification

## Purpose

Let users browse and manage camera files with the same visual cues as the camera dashboard.

## Requirements

### Requirement: Gallery appearance follows the dashboard
Files SHALL use the dashboard background, panels, text hierarchy and accent in both themes. Media labels and selection indicators MUST remain legible over light and dark thumbnails.

#### Scenario: Browse camera media
- **WHEN** the user opens Files in either theme
- **THEN** camera status, filter controls, date headings and thumbnails share aligned edges, active filters are distinguishable and no empty transfer panel separates filters from media

### Requirement: Gallery actions leave media reachable
Users SHALL be able to reach every thumbnail and paging control without an overlapping action button. Existing filters, preview, favorite, selection, download and delete behavior MUST be preserved.

#### Scenario: Select files on a narrow screen
- **WHEN** the user selects items and scrolls to the last row
- **THEN** the selected count and separate Download and Delete actions remain visible without covering the last row or blocking pull-up paging

#### Scenario: Transfer progress
- **WHEN** a transfer runs and finishes
- **THEN** overall and current-file progress appear during transfer and the gallery reclaims the space after feedback ends without losing the current item
