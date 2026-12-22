## Why

A network trim may start video on the preceding sync frame but omit sound up to the mark.

## What Changes

- Align audio selection with the actual video start when downloading a clip.

## Capabilities

### New Capabilities

- `download-trim-sync`: Retain synchronized audio from the first exported video frame.

### Modified Capabilities

None.

## Impact

Android trimmed downloads only; keep whole downloads and original files unchanged.
