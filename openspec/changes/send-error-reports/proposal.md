## Why

Failures such as a camera that goes silent happen away from the developer, and are known only when an owner sends a log file.

## What Changes

- Add an option to send crashes and a fixed list of events to Sentry, off by default.
- Keep the full log on the phone: it holds file names, camera names and addresses.

## Capabilities

### New Capabilities
- `error-reports`: reports of failures that the owner agreed to send.

### Modified Capabilities
None.

## Impact

One new dependency, `sentry-android-core`, without its native and screen recording parts. Uses mobile data when on.
