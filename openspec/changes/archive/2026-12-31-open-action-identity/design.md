# Design

## Context

The installed ID already differs from the original Java package. Two older preference files coexist with the current settings. Android indexes downloads by relative folder.

## Goals / Non-Goals

Use io.longday.openaction consistently. Preserve existing media, pairing data, download resume records and battery history. No media relocation, protocol changes, package ID change or removal of attribution.

## Decisions

Move both source trees and update component names, actions, layouts and current instructions. Before startup consumers run, copy typed preferences into separate Open Action stores and remove the legacy stores only after a successful synchronous commit. Keep the existing general settings store independent. Use a single exact folder list for MediaStore lookup, with the new folder first for writes.

## Risks / Trade-offs

External shortcuts naming the old class explicitly may need recreation. Dynamic camera shortcuts refresh on launch. Existing files keep their paths and any resumed transfer keeps its original URI.
