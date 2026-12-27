# Spec Delta

## Purpose

Use Android companion association for camera discovery without losing manual control or existing pairings.

## ADDED Requirements

### Requirement: Owner-controlled association
The app SHALL support system-assisted discovery and association on compatible phones, only for a camera the owner selects. System association MUST NOT imply camera authorization or an active control channel.

#### Scenario: Discovery succeeds
- **WHEN** the owner selects a supported camera and approves Android association
- **THEN** Open Action uses that device for normal camera pairing and reports Connected only after the control channel is established

#### Scenario: Association unavailable
- **WHEN** the user dismisses or denies association, required access is revoked, or the phone lacks support
- **THEN** existing saved cameras remain usable with the ordinary permission and manual discovery flow
- **AND** the app does not repeatedly prompt or claim access it lacks

### Requirement: Reconnection respects intent
Companion availability SHALL respect per-camera auto-connect preferences, explicit disconnect, removal and Close app.

#### Scenario: Device reappears
- **WHEN** an eligible camera becomes available while the library is active
- **THEN** at most one connection attempt starts for that camera and an explicit disconnect remains effective

#### Scenario: Forget a camera
- **WHEN** the owner removes a camera with an app-owned association
- **THEN** its association and reconnect eligibility are removed without affecting other devices
