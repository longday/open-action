# Camera remote

## Purpose

Show the current shutter action without relying on a text glyph or a particular font scale.

## ADDED Requirements

### Requirement: Shutter indicates the capture action
The dashboard SHALL show the existing localized shutter action in a fixed circular ring with a visible gap around its center. It SHALL retain the 76 dp target, press feedback and availability rules in either theme.

#### Scenario: Start video
- **WHEN** the shutter offers video start
- **THEN** its center is a red disk

#### Scenario: Stop video
- **WHEN** the shutter offers stop
- **THEN** its center is a smaller red square with rounded corners

#### Scenario: Take a photo
- **WHEN** the shutter offers a still capture
- **THEN** its center is a light disk distinguishable from the surrounding gap
