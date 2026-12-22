## Why

The installed Open Action app still uses its upstream project name for code, storage, logs and some translations. Make the identity consistent without losing users’ data.

## What Changes

- Align the Android namespace, resources, log tooling and new media destinations with Open Action.
- Migrate private settings on update and keep old downloads discoverable without moving files.

## Capabilities

### New Capabilities

- `app-identity`: Consistent Open Action identity and update continuity.

### Modified Capabilities

None.

## Impact

Android components, tests, developer tools and listing metadata. Keep the installed package, signing, protocol and upstream attribution unchanged.
