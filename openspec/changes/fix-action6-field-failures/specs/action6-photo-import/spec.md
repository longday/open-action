# Spec Delta

## Purpose

Import complete Osmo Action 6 JPEGs without modifying their contents or creating duplicate copies.

## ADDED Requirements

### Requirement: Padded JPEG completion
The importer SHALL accept a completed JPEG transfer with a start marker and a final end marker followed by zero or more zero bytes. It MUST preserve the entire payload and apply existing duplicate checks.

#### Scenario: Padded camera file
- **WHEN** the camera returns a complete JPEG with 872 zero bytes after the final FF D9, including when markers and padding cross read boundaries
- **THEN** the first import saves the original bytes including EXIF and padding, and a subsequent import with the saved copy present reports a duplicate

#### Scenario: Invalid body or failed fetch
- **WHEN** the start or end marker is missing, a nonzero trailer follows the final end marker, or the transfer fails despite a complete-looking body
- **THEN** no photo is published or recorded as imported, and a transfer failure takes precedence over content validation
