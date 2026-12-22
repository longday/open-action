# Design

## Context

The existing HTTP trim uses MediaExtractor and MediaMuxer for audio/video only. Action 6 originals additionally contain djmd, dbgi and timecode, so that path cannot produce a lossless location copy.

## Goals / Non-Goals

Support explicit local work without camera, cloud APIs, broad media access or automatic background imports. Do not claim Google Photos acceptance without a separate private import.

## Decisions

- Use the Android document picker and a lifecycle-owned worker. Publish new MediaStore items only after successful processing. Clean up on errors and cancellation. Do not log media contents.
- Inspect bounded MP4 tables and timed djmd samples. Accept a valid fix only when its clock agrees with recording start plus sample time and progresses consistently, rejecting frozen, missing and unrelated timestamps. Recording GPS time is the sender clock, not independent proof of the phone sensor age. Use the current remote freshness ceiling of 30 seconds and allow up to two seconds of clock quantization lead. Preserve media offsets and all track bytes when writing QuickTime location metadata.
- For split copies use an interior sync frame at or after the chosen second. Copy audio and video by presentation time to separate muxers with coherent time origins. No arbitrary byte cuts or silent re-encoding.

## Risks / Trade-offs

- Non-seekable providers and unsupported layouts → fail clearly without modifying the input.
- Location disclosure → explicit action, privacy notice and local-only processing. Google Photos display requires user-controlled private import.
- Software can validate clocks, not reconstruct a missing sensor fix → never synthesize coordinates from phone location or other files.
