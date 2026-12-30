# Design

## Context

GpsService receives numeric camera reports even with the dashboard detached. CameraStatus distinguishes confirmed recording from pre-recording and unknown state. GPS upload ticks can be disabled. A cached recording flag alone does not prove that reports are still arriving.

## Goals / Non-Goals

Provide a single phone reminder for ongoing recording. Do not change Bluetooth traffic, GPS cadence, notification settings or power policy. No signal-loss alert in this change.

## Decisions

- Track confirmation by current link generation using elapsed time. Refresh the evidence on each numeric report, not just changed values. Remove it on transport teardown. Bound freshness using the existing live-status policy and test silent expiry.
- Use one service-owned schedule across peers. Recheck live evidence before each one-shot request; do not rely on an indefinitely repeating waveform. Skip missed pulses rather than emitting a burst after sleep.
- Use the Android vibration API with the normal VIBRATE permission and alarm usage. Android mutes notification usage in silent mode, in Do Not Disturb and with notification vibration off. Alarm usage passes all of these except total silence, also for users who never opened the setting, because reminders are on by default. The switch in the app turns them off. A report of missing reminders on a Xiaomi phone led to this change, but its cause is not confirmed. Respect remaining system suppression and unavailable hardware. Do not schedule alarms or hold a wake lock to force delivery.
- Put duration in milliseconds and interval in seconds in localized app settings. Validate before persistence and propagate changes to the running service. Keep settings independent of camera identity.

## Risks / Trade-offs

- Android sleep and vendor policies can affect delivery. Check actual requests with the screen off on a physical phone and distinguish suppression from missing scheduling.
- A late callback from a replaced link can mislead users. Accept only current-generation evidence and require fresh confirmation after reconnect.
