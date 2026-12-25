# Design

## Context

The gallery combines an XML toolbar and floating actions with an adaptive grid. DownloadCoordinator hides an idle progress area with INVISIBLE. The dashboard uses DashboardPalette rather than the gallery's warm background and teal filters.

## Goals / Non-Goals

Share dashboard styling and recover idle space. Keep the current adapter, media model, preview, paging and transfer lifecycle. Do not retheme unrelated screens.

## Decisions

- Apply DashboardPalette to gallery views instead of duplicating day/night colors or changing shared Material defaults. Group status and checkable filters above the grid, retaining horizontal scrolling for long translations.
- Keep full-width date headings and the existing span calculation. Round thumbnail edges, preserve badge contrast and reset checked styling on recycled cells.
- Replace overlapping floating placement with a bottom action row. Keep Delete secondary and selection-only. Place transfer feedback above the actions rather than reserving a blank toolbar area. Preserve final feedback timing and the visible grid anchor.

## Risks / Trade-offs

- Less grid height during transfers → keep feedback compact and test landscape with long labels.
- Moving actions can break paging → anchor the spinner to the grid and test the final row with selection active.
