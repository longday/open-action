# Design

## Context

The local split already remuxes one video track with audio into pending MediaStore outputs. Camera downloads use a separate network path.

## Goals / Non-Goals

Keep one interval, offline. No exact-frame transcoding, telemetry rewriting or camera transfer changes.

## Decisions

Switch between split and trim instead of displaying both forms. Validate whole seconds against the loaded duration. Use video sync boundaries rather than cutting through dependent pictures. Share the track selection, sample copy and lifecycle with split. Stop reading at the end sync, or drain at EOF. Keep GPS export separate.

## Risks / Trade-offs

Long GOPs can include extra seconds. State this before saving and report actual boundaries. Retain pending-output cleanup on errors and cancellation.
