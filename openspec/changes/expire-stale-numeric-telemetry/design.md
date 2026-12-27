# Design

## Context

Issue #5 reproduced with one recording observation followed by mode-only updates every 1.5 seconds. After 14 seconds the screen still showed the original five-second timer. A fresh numeric update restored the correct state without a new link. Either message type updates StatusFeed; successful writes are not replies.

## Goals / Non-Goals

Expire observations independently of GATT ownership. Keep the existing four-second safety gates on camera commands. Do not introduce new radio traffic, synthetic stops, forced disconnects or changes to retry budgets.

## Decisions

- Use elapsed time and the existing four-second numeric validity window for presentation. Do not change reminder or command readiness policy. A 1.5 s check after more than 2 s of silence normally polls at 3 s; missing that answer can push the next reply to 4.5 s.
- Re-evaluate at the first instant past the deadline even when all replies cease. Have the service own expiry and recheck timestamps on return. Repeated identical numeric reports extend validity; mode packets, accepted writes and obsolete link generations do not. Cancel outstanding work on teardown.
- Keep the link phase and independently observed text separate from numeric state. Expire stale numeric fields on remote, library and notification together. Retain saved measurements as historical; never persist recording as a fact. A new report cannot refresh fields it omits.

## Risks / Trade-offs

- A missed reply may cause a short unknown interval. Test the inclusive boundary and recovery at 4.5 s. Reconsider the shared limit only after measuring hardware intervals and agreeing on the trade-off between false reminders and brief gaps.
- Complete silence with accepted writes cannot establish a physical disconnect. Expire data without claiming the radio is down. Preserve established failure handling for actual disconnects and rejected writes.
