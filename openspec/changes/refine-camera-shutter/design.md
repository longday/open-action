# Design

## Context

The remote updates on telemetry events. A text glyph scales with the user's font, independently of the fixed touch target.

## Goals / Non-Goals

Keep the touch target and accessible label aligned with the visible action. Do not change recording logic or request camera access.

## Decisions

Use an inset shape and outer ring with the existing Android button ripple. Reuse the background between action changes instead of formatting a glyph or rebuilding it for each telemetry event. Use a dark gap so the white photo disk stays visible in the light theme.

## Risks / Trade-offs

The disconnected button must still look disabled. Check both the live and dimmed states. Test stop presentation without starting a camera recording.
