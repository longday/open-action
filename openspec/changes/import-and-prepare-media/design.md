# Design

## Context

Whole downloads are resumable. Current local trim and split preserve A/V timing but drop timed tracks. Camera-side trimming would discard GPS before processing.

## Goals / Non-Goals

Reuse complete local originals and existing keyframe alignment. No automatic gallery import, camera deletion, SMB service, cloud upload or claim about private Google Photos ingestion.

## Decisions

- Hand completed original downloads to local processing. Allow the user to choose a folder through Android and publish only new results. Reuse the local picker for offline work. Keep ordinary download available.
- Read timed GPS on the source timeline. Choose the position as dji-geotag.ts does: the first one, the first after a jump of the GPS clock, or the last one the camera knew when that clock stands still. Search each actual output interval independently. Do not compare with the camera's clock: in 10 of 11 real recordings with live GPS it was an hour off. Do not infer position from another clip. Write matching ISO 6709 QuickTime Keys and UserData coordinates rounded to five decimals as in dji-geotag.ts.
- Stage seekable output locally when needed. Copy non-video selections unchanged. Clean up failed outputs, never delete pre-existing files, and disclose location before export.

## Risks / Trade-offs

Local staging costs space but permits retry after a transfer or provider failure without changing the original. A validated timestamp cannot prove the phone sensor age. A chosen folder may be synced by another app.
