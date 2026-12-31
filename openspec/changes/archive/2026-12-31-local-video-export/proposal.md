# Proposal

## Why

Downloaded originals need a separate preparation step for photo libraries. The existing preview trim requires a camera and cannot split a local clip or preserve DJI telemetry in a geotagged copy.

## What Changes

- Offer explicit local MP4 processing on My cameras, independent of camera connections and imports.
- Export a separate location copy only from a valid synchronized Action 6 GPS stream, or split a video into two playable audio/video copies at a chosen keyframe near a requested position.
- Never replace the source, upload files or enable automatic import.

## Capabilities

### New Capabilities
- `local-video-export`: Local MP4 selection, location export and splitting.

### Modified Capabilities

## Impact

Android document picker, pending MediaStore outputs, local MP4 processing and six UI locales. No changes to camera commands or permissions.
