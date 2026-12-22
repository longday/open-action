# Design

## Context

Android can seek audio and video independently. A shared output timestamp offset alone cannot recover omitted packets.

## Goals / Non-Goals

Preserve the source A/V offset without re-encoding. Do not change the requested end or whole-file transfers.

## Decisions

Resolve the preceding video sync first, then position selected tracks at that time. Use a private Android export over loopback HTTP with a real Action 6 recording and compare packet hashes and relative timestamps.

## Risks / Trade-offs

An extra seek can cost a range request. Avoid it at zero. Do not publish the test footage to the gallery.
