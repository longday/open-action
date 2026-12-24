package io.longday.openaction.rsdk

import io.longday.openaction.core.LaunchReconnect
import org.junit.Assert.assertEquals
import org.junit.Test

class GpsSyncStateTest {
    @Test fun stateTimeFollowsEachCameraAcrossSelectionAndReconnection() {
        val times = GpsSyncState.PhaseTimes()
        val active = GpsSyncState.Phase.ACTIVE
        val starting = mapOf("A" to GpsSyncState.Phase.STARTING)
        val both = mapOf("A" to active, "B" to active)
        assertEquals(10L, times.since("A", 10))
        assertEquals(10L, times.since("A", 15))
        times.transition(emptyMap(), starting, 20)
        assertEquals(20L, times.since("A", 25))
        times.transition(starting, both, 30)
        val retry = both + ("B" to GpsSyncState.Phase.RECONNECTING)
        times.transition(both, retry, 40)
        assertEquals(30L, times.since("A", 45))
        assertEquals(40L, times.since("B", 45))
        times.transition(retry, both, 50)
        times.transition(both, both - "A", 60)
        assertEquals(60L, times.since("A", 100))
        assertEquals(50L, times.since("B", 100))
    }

    @Test fun onlyInitialLaunchFailuresBypassManualFeedback() {
        val target = RemoteCameraTarget("AA:00:00:00:00:13", "Camera", 6)
        val recovery = LaunchReconnect.recovery
        val received = mutableListOf<GpsSyncState.FailureKind>()
        val listener = GpsSyncState.FailureListener { received += it.kind }
        GpsSyncState.addFailureListener(listener)
        try {
            GpsSyncState.connectionFailed(target, recovery.begin(target.address, true))
            assertEquals(true, recovery.failed(target.address))
            GpsSyncState.connectionFailed(target, recovery.begin(target.address, false))
            assertEquals(false, recovery.failed(target.address))
            GpsSyncState.reportFailure(GpsSyncState.Failure(GpsSyncState.FailureKind.LINK_LOST))
            GpsSyncState.reportFailure(GpsSyncState.Failure(GpsSyncState.FailureKind.BLUETOOTH_UNAVAILABLE))
            assertEquals(listOf(GpsSyncState.FailureKind.CONNECT_FAILED, GpsSyncState.FailureKind.LINK_LOST,
                GpsSyncState.FailureKind.BLUETOOTH_UNAVAILABLE), received)
        } finally {
            GpsSyncState.removeFailureListener(listener)
            recovery.clear(target.address)
        }
    }
    @Test fun failuresReachOnlyCurrentListenersWithoutReplay() {
        val received = mutableListOf<GpsSyncState.Failure>()
        val listener = GpsSyncState.FailureListener { received += it }
        val target = RemoteCameraTarget("A", "Camera A", 6)
        val failure = GpsSyncState.Failure.connectFailed(target)
        GpsSyncState.reportFailure(GpsSyncState.Failure(GpsSyncState.FailureKind.LOCATION_UNAVAILABLE))
        GpsSyncState.addFailureListener(listener)
        try {
            GpsSyncState.reportFailure(failure)
        } finally {
            GpsSyncState.removeFailureListener(listener)
        }
        GpsSyncState.reportFailure(failure)
        assertEquals(listOf(failure), received)
        assertEquals(target, received.single().retryTarget)
    }
}
