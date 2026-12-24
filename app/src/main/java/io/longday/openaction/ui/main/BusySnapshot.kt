package io.longday.openaction.ui.main

import io.longday.openaction.core.FirstRunGuide
internal data class BusySnapshot(
    val foreground: Boolean,
    val uiAlive: Boolean,
    val reopening: Boolean,
    val special: Boolean,
    val dashboardVisible: Boolean,
    val controlsUnlocked: Boolean,
    val gpsLocked: Boolean,
    val gpsPending: Boolean,
    val connecting: Boolean,
    val scanPending: Boolean,
    val scanning: Boolean,
    val transferring: Boolean,
    val resumeOnRejoin: Boolean,
    val datalinkHeld: Boolean,
    val sessionInFlight: Boolean,
    val wifiUp: Boolean,
    val joinerHeld: Boolean,
    val gattHeld: Boolean,
    val streamBusy: Boolean,
    val streaming: Boolean,
    val recentSleepReady: Boolean,
) {
    fun blocksAppearanceRecreate() = blocksDiscovery()

    fun blocksDiscovery() = reopening || !foreground || !uiAlive || special ||
        !dashboardVisible || gpsLocked || gpsPending || connecting || scanPending || scanning ||
        transferring || resumeOnRejoin || datalinkHeld || sessionInFlight || wifiUp ||
        joinerHeld || gattHeld || streamBusy || streaming

    // FirstRunGuide checks foreground, visibility and special launches separately.
    fun blocksFirstRunGuide() = gpsLocked || scanning || connecting || transferring || wifiUp ||
        gpsPending || scanPending || streamBusy || streaming

    fun blocksWake() = !foreground || !controlsUnlocked || !dashboardVisible || connecting ||
        wifiUp || transferring || streamBusy || streaming || scanning || !recentSleepReady
}
