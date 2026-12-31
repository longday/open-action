# camera-connection Specification

## Purpose

Recover remote and Offload connections from transient Bluetooth setup failures without replaying camera actions.

## Requirements

### Requirement: Bounded setup recovery
The app SHALL make one fresh connection attempt to the same camera for a transient setup failure before readiness. It SHALL bound the wait for MTU negotiation and service discovery, preserve the requested operation and never toggle Bluetooth or replay capture commands.

#### Scenario: First attempt fails
- **WHEN** initial connection fails with GATT 133, MTU negotiation is rejected, or the link drops during negotiation with status 22
- **THEN** the failed session is released and a successful retry continues the original remote or Offload request once

#### Scenario: Slow Bluetooth setup
- **WHEN** the BLE link connects within 12 seconds
- **THEN** the app SHALL allow a fresh 40 seconds total for MTU, discovery, notifications and arming, including on reconnect
- **AND** if MTU negotiation times out, the app SHALL close the link without automatic retry and allow manual retry

#### Scenario: Both attempts fail
- **WHEN** the second attempt fails or times out
- **THEN** the user sees a localized failure and an explicit way to retry the original operation, not just the saved camera list
- **AND** diagnostics identify the stage and available status without credentials or personal identifiers

#### Scenario: Recovery no longer applies
- **WHEN** the user cancels, switches cameras, permission is denied, or the owning session ends
- **THEN** recovery stops and stale callbacks cannot advance or close another connection
