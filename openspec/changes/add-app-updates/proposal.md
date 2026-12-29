# Proposal

## Why

Copies installed from an APK never learn about new versions.

## What Changes

- Check GitHub releases when the app starts and on request.
- Optionally download a new version, then offer to install it at the start.
- Publish signed releases from version tags.
- Do nothing in copies that a store installed.

## Capabilities

### New Capabilities

- `app-updates`: finding, downloading and offering new versions outside stores.

### Modified Capabilities

None.

## Impact

App settings, app start, a permission to request installs, a release workflow and strings in six locales. Releases need a permanent signing key kept by the owner. Copies signed with another key must be reinstalled once.
