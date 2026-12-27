# Design

## Context

GpsService builds the ongoing notification with only a stop action. MainActivity is singleTop; VideoExportActivity can sit above it. MainActivity.onStop releases the UI binding and listeners, not the started service.

## Goals / Non-Goals

Return through normal launcher semantics. Do not introduce another owner of BLE state, change battery policy or assume that #5 is a transport defect.

## Decisions

- Use a distinct immutable activity PendingIntent targeting MainActivity with NEW_TASK and RESET_TASK_IF_NEEDED. Match the existing task's launch filter without its extras; fall back to MAIN/LAUNCHER without a task. A launcher-only intent can stack a second main screen after a shortcut launch. CLEAR_TOP would discard the editor. Keep the service action separate.
- Compare task identity, service lifetime, radio events and observation timestamps independently. Do not reconnect on resume to conceal missing UI data. If a defect is reproduced, isolate the failing layer before proposing a change.

## Risks / Trade-offs

- Simulated telemetry cannot prove GATT continuity. Record hardware checks separately.
- Locked devices can defer return. Verify after normal unlock, never bypass the lock.
