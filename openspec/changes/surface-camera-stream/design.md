# Design

## Context

CameraLibraryView uses a weighted 1:3 action row. RtmpForm saves settings and RtmpCoordinator returns to the selector. SessionLockBanner currently treats a status tap as a stop request. The remote and stream cannot share the BLE link.

## Goals / Non-Goals

Make access direct without shrinking Remote. Keep setup and control in one place. Do not introduce a second streaming engine, change credential persistence, transmit new protocol commands or automatically disconnect GPS.

## Decisions

- Use a two-row left column only for supported models. Measure the right button against the full column, including its gap. Let translated labels wrap and increase row height instead of reducing touch targets. A third equal-width button would demote Remote.
- Route both entries to one scrollable dashboard screen keyed by camera address, not a modal dialog. Group destination and masked Wi-Fi credentials separately from video quality, resolution and supported stabilization. Preserve limits and existing validation. Recheck availability at Start.
- Separate navigation from session ownership. Keep the coordinator and its session generation guard. Render the current step, explicit Cancel or Stop, battery when known and a persistent terminal reason. Back returns home; card status and the advanced banner reopen the owner rather than stopping. Suppress competing starts and ignore stale callbacks.

## Risks / Trade-offs

- A saved camera can be offline → retain access to setup, explain the state and offer rescan. Never substitute another detected device.
- A wider status surface risks leaking credentials → use a safe host label only, never URL paths, query strings, user info or Wi-Fi passwords. Keep sensitive input masked.
- Banner behavior changes → replace tap-to-stop wording in all locales and preserve GPS banner behavior.
