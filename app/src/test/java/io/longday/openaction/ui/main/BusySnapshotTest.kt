package io.longday.openaction.ui.main

import org.junit.Assert.*
import org.junit.Test

class BusySnapshotTest {
    private val idle = BusySnapshot(
        foreground = true,
        uiAlive = true,
        reopening = false,
        special = false,
        dashboardVisible = true,
        controlsUnlocked = true,
        gpsLocked = false,
        gpsPending = false,
        connecting = false,
        scanPending = false,
        scanning = false,
        transferring = false,
        resumeOnRejoin = false,
        datalinkHeld = false,
        sessionInFlight = false,
        wifiUp = false,
        joinerHeld = false,
        gattHeld = false,
        streamBusy = false,
        streaming = false,
        recentSleepReady = true,
    )

    @Test fun eachGateUsesItsOwnSubset() {
        fun gates(s: BusySnapshot, appearance: Boolean, guide: Boolean, wake: Boolean) {
            assertEquals(s.toString(), appearance, s.blocksAppearanceRecreate())
            assertEquals(s.toString(), appearance, s.blocksDiscovery())
            assertEquals(s.toString(), guide, s.blocksFirstRunGuide())
            assertEquals(s.toString(), wake, s.blocksWake())
        }
        gates(idle, false, false, false)
        gates(idle.copy(foreground = false), true, false, true)
        gates(idle.copy(uiAlive = false), true, false, false)
        gates(idle.copy(reopening = true), true, false, false)
        gates(idle.copy(special = true), true, false, false)
        gates(idle.copy(dashboardVisible = false), true, false, true)
        gates(idle.copy(controlsUnlocked = false), false, false, true)
        gates(idle.copy(gpsLocked = true), true, true, false)
        gates(idle.copy(gpsPending = true), true, true, false)
        gates(idle.copy(connecting = true), true, true, true)
        gates(idle.copy(scanPending = true), true, true, false)
        gates(idle.copy(scanning = true), true, true, true)
        gates(idle.copy(transferring = true), true, true, true)
        gates(idle.copy(resumeOnRejoin = true), true, false, false)
        gates(idle.copy(datalinkHeld = true), true, false, false)
        gates(idle.copy(sessionInFlight = true), true, false, false)
        gates(idle.copy(wifiUp = true), true, true, true)
        gates(idle.copy(joinerHeld = true), true, false, false)
        gates(idle.copy(gattHeld = true), true, false, false)
        gates(idle.copy(streamBusy = true), true, true, true)
        gates(idle.copy(streaming = true), true, true, true)
        gates(idle.copy(recentSleepReady = false), false, false, true)
    }
}
