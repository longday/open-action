## Context

Files uses DUML SetTime. Remote uses R-SDK over GATT. The GPS timestamp does not establish that the camera sets its clock.

## Goals / Non-Goals

Send current phone time on supported connections. Do not open Wi-Fi from Remote or interrupt recording.

## Decisions

Use a monotonic one-minute interval and sample wall time and timezone at send time. Reuse the existing session loop and receiver. Require a camera response before enabling repeated SetTime over Remote.

## Risks / Trade-offs

Firmware may ignore a request. Never infer clock accuracy from transport success.
