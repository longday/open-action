# Proposal

## Why

A failed automatic connection opens a retry dialog even though the user only opened My cameras. The dialog covers saved readings and interrupts unrelated work, especially when several cameras are unavailable.

## What Changes

- Show initial launch connection failures on the affected cards instead of opening dialogs.
- Offer Try to wake when the existing wake policy allows it, otherwise Retry connection. Neither action runs automatically.
- Preserve manual connection feedback, historical readings, launch preferences and access to Files.

## Capabilities

### New Capabilities
- `camera-library`: Add recovery from failed launch connections to the card behavior introduced by the unarchived `camera-library-home` change.

### Modified Capabilities

## Impact

Android remote session failure reporting, library state, card rendering and localized actions. No camera protocol, permission, dependency or media transfer changes.
