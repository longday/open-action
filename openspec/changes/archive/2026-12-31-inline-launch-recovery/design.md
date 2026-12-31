# Design

## Context

GpsService recognizes ACTION_LAUNCH, but both immediate setup rejection and a session ending before its first connection can produce the same retry target as a manual start. GpsSyncCoordinator opens a dialog for that target. DashboardCameraMenu already delegates wake eligibility and execution to CameraWakeController.

## Goals / Non-Goals

**Goals:** Preserve attempt identity across asynchronous callbacks and keep the library usable when the activity is recreated.

**Non-Goals:** No persistent failure history, new retry scheduler, changes to BLE timing, or changes to manual and post-connection failures.

## Decisions

- Carry launch origin on the individual attempt through both failure exits. Do not infer it from the current preference: opted-in cameras also accept manual starts. Keep established-link loss on its existing path.
- Keep failed addresses with process-local session state, not a dialog or a one-shot activity listener. Publish changes through the existing state notification path. Reject superseded attempts by identity before recording failure. Clear on replacement, success, opt-out or removal; never persist a translated message.
- Derive the action from the existing wake policy at render and tap time. Refresh visible cards at eligibility expiry and on resume rather than polling. Resolve the current saved row by normalized address and reuse existing guarded manual actions. Reject stale taps rather than silently substituting a different command.

## Risks / Trade-offs

- A delayed event could affect another same-name camera → use addresses throughout, including accessible action labels and callbacks.
- Rebinding on telemetry could disturb focus → update the recovery view only on recovery state changes.
- Process death discards failures → a new process evaluates its own launch attempts; existing persisted sleep eligibility remains authoritative.
