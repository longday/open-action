package dev.konraditurbe.osmosis.rsdk

import org.junit.Assert.assertEquals
import org.junit.Test

class GpsSyncStateTest {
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
