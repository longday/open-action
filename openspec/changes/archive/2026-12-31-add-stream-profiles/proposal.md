# Proposal

## Why

Stream currently remembers a single RTMP destination and Wi-Fi combination. Switching setups overwrites it, and the latest status line does not show which startup steps have finished or where setup stalled.

## What Changes

- Create, edit, delete and select named profiles on Stream. Preserve the existing destination and network as the initial profile. Save profiles independently of starting a stream.
- Show the full RTMP URL and network name in the editor without masking or eye icons. Keep only the password hidden with an independent reveal button.
- Show a compact checklist of actual camera startup steps, with elapsed times and the failed or cancelled step. Keep video controls separate.

## Capabilities

### New Capabilities

- `stream-profiles`: manage reusable destinations and follow startup of the selected profile.

### Modified Capabilities

None. The related `camera-stream` capability is still an in-flight change, not a published spec.

## Impact

Android Stream form, local camera preferences, RTMP coordinator and step callbacks, six locales, tests and user instructions. No change to BLE frames, Stop behavior or the camera's choice of transport.
