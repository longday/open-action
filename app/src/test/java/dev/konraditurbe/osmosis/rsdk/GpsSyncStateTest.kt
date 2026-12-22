package dev.konraditurbe.osmosis.rsdk

import dev.konraditurbe.osmosis.core.LaunchReconnect
import org.junit.Assert.assertEquals
import org.junit.Test

class GpsSyncStateTest {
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
