# Spec Delta

## Purpose

Keep device-specific file access and connection recovery tied to evidence for each supported model.

## ADDED Requirements

### Requirement: Indexed Action originals
Files SHALL resolve indexed media to the correct original on each verified Action 1, 2 and 3 transport. A successful listing MUST NOT be presented as proof that downloading works.

#### Scenario: Indexed listing
- **WHEN** the camera returns numeric file indices without path strings
- **THEN** the app preserves the item and storage identity through preview and import without relying on path-only storage probes

#### Scenario: Transfer unavailable
- **WHEN** the verified original transport cannot be established or the AP drops
- **THEN** the user sees the failed step rather than a successful or empty import, and earlier completed files remain accessible

### Requirement: Aircraft-specific QuickTransfer
The app SHALL use confirmed model-specific approval and session behavior for Neo 2 and Mini 3, preserving Mavic 3 behavior. Unknown devices MUST NOT acquire verified status merely by parsing an advertisement or list.

#### Scenario: Authorized aircraft
- **WHEN** the owner follows the verified approval flow for the detected aircraft
- **THEN** Files can open the session, page without duplicates, preview and copy a selected original before releasing the lease

#### Scenario: Missing session evidence
- **WHEN** the expected identity or session response is missing
- **THEN** the app reports the failed step without guessing identifiers, exposing private data or issuing destructive commands

### Requirement: Xtra connection recovery
Files SHALL distinguish loss of an established Xtra connection from initial network absence, an authentication error and an intentional disconnect. Connection loss alone MUST NOT trigger password replacement.

#### Scenario: Connection drops during import
- **WHEN** an established Xtra connection drops during a transfer
- **THEN** the app preserves eligible work and offers recovery or return to cameras without treating the loss as rejected credentials

#### Scenario: Owner leaves Files
- **WHEN** the user intentionally disconnects or returns to cameras
- **THEN** the app releases that session without a password prompt or an unwanted reconnect
