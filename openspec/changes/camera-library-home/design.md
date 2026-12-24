# Design

## Context

RemoteDashboardView currently combines discovery, telemetry, capture and preferences. MainActivity opens the selector for Files. ScanCoordinator has distinct pick and launcher shortcut routes; the shortcut enters the remote, not the gallery. The service can own two peers while the gallery requires an exclusive connection. The existing camera-remote change retains the capture and lock rules; this change relocates discovery and global preferences.

## Goals / Non-Goals

**Goals:** Separate screen selection from service state and preserve one camera identity across asynchronous work. Reuse existing scan, pairing, settings, history and gallery code.

**Non-Goals:** New protocol operations, pairing shortcuts that bypass consent, background imports, automatic transport switching, or replacing Android Views.

## Decisions

- Keep one activity. Use explicit library, settings and addressed remote destinations instead of inferring the visible page from the selected peer. Keep the existing gallery flow and return to the library through the Back dispatcher. Save the visible destination across recreation; never replay a completed action. Normal launch reconnect updates cards. Explicit launcher shortcuts still open the target remote.
- Bind each action to the normalized saved address. Resolve the latest row at dispatch. A pending Files request has one address and one scan generation; consume a matching hit once, before starting the existing guarded connection. Do not reuse a name-based pick or remote shortcut callback. Cancel on Back, replacement, removal, failure or timeout. Keep the existing selector's additional actions reachable via discovery, not as a mandatory step for Files.
- Render a remote only for its requested target. While selection is pending, never bind the previous peer's shutter. Keep recording, lock, gesture, group and sleep protections. Explain exclusive-link conflicts rather than calling Disconnect.
- Use bounded foreground BLE windows on the idle library. Explicit actions preempt discovery. Match enabled saved addresses, not cached visibility. Keep a per-address hold after deliberate disconnect across activity recreation. Three consecutive complete negative windows release it; errors and interruptions do not count.
- Use per-address measurements for display only. Show one offline timestamp under the name: the latest confirmed remote or gallery connection, or a labeled last reading when legacy data cannot establish the connection time. Keep individual times in tooltips and accessible descriptions. Separate cached values from fresh ones on partial reconnect. Keep charge and free space primary, use localized units and retain precision for small amounts. Keep histories keyed by address even when a different peer is selected. Avoid rebuilding the list for timer ticks.
- Use the same guarded scan action for Add and pull-to-refresh, only from the library at its upper edge. Preserve scan recovery and first-use help. Move existing settings controls rather than duplicating preference listeners. Keep direct actions visually distinct from detail links and provide accessible labels for repeated buttons.

- Record confirmed remote intervals separately from battery samples in the same local history database. Use elapsed time for durations, wall time for display and a ten-second checkpoint for interrupted sessions. Keep seven days and clip only the aggregate to the selected window.

## Risks / Trade-offs

- Wrong camera after reordering or delayed permission → test duplicate aliases, out-of-order advertisements, cancellation and selection changes.
- Navigation during recording → keep the service independent of screen visibility, retain touch lock and show the active peer on return.
- Large text or long translations → allow cards to grow, preserve touch targets and check compact widths and both themes.
- New home conflicts with older navigation instructions → update affected user guidance and tests while preserving existing manual transfer safeguards.
