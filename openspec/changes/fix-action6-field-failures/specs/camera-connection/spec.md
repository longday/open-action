# Spec Delta

## Purpose

Recover remote and Offload connections from transient Bluetooth setup failures without replaying camera actions.

## ADDED Requirements

### Requirement: Bounded setup recovery
The app SHALL make one fresh connection attempt to the same camera for a transient setup failure before readiness. It SHALL bound the wait for MTU negotiation and service discovery, preserve the requested operation and never toggle Bluetooth or replay capture commands.

#### Scenario: First attempt fails
- **WHEN** initial connection fails with GATT 133, MTU negotiation is rejected or stalls, or the link drops during negotiation with status 22
- **THEN** the failed session is released and a successful retry continues the original remote or Offload request once

#### Scenario: Both attempts fail
- **WHEN** the second attempt fails or times out
- **THEN** the user sees a localized failure and an explicit way to retry the original operation, not just the saved camera list
- **AND** diagnostics identify the stage and available status without credentials or personal identifiers

#### Scenario: Recovery no longer applies
- **WHEN** the user cancels, switches cameras, permission is denied, or the owning session ends
- **THEN** recovery stops and stale callbacks cannot advance or close another connection
