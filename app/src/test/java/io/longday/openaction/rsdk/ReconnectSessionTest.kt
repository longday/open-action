package io.longday.openaction.rsdk

import org.junit.Assert.*
import org.junit.Test

class ReconnectSessionTest {
    @Test fun initialPairingFailureDoesNotReconnect() {
        val s = ReconnectSession()
        val t = s.begin()
        assertNull(s.lost(t, 0))
        assertFalse(s.connected(t, 100))
    }

    @Test fun exhaustedGattSetupDoesNotStartAnotherBudgetOrStopAnotherCamera() {
        val a = ReconnectSession()
        val b = ReconnectSession()
        val first = a.begin()
        val second = b.begin()
        assertTrue(b.connected(second, 0))
        assertNull(a.lost(first, 24_000))
        assertFalse(a.isCurrent(first))
        assertTrue(b.isCurrent(second))
    }

    @Test fun lossHasThreeBoundedAttemptsAndNoDuplicateScheduling() {
        val s = ReconnectSession()
        var token = s.begin()
        assertTrue(s.connected(token, 0))
        for (delay in listOf(1_000L, 3_000L, 6_000L)) {
            val next = requireNotNull(s.lost(token, 1_000))
            assertEquals(delay, next.delayMs)
            assertNull(s.lost(token, 1_001))
            assertFalse(s.connected(token, 1_001))
            assertTrue(s.beginRetry(next.token))
            assertFalse(s.beginRetry(next.token))
            token = next.token
        }
        assertNull(s.lost(token, 1_100))
        assertFalse(s.isCurrent(token))
    }

    @Test fun mtuTimeoutDuringRecoveryStopsFurtherAutomaticAttempts() {
        val s = ReconnectSession()
        val initial = s.begin()
        assertTrue(s.connected(initial, 0))
        val retry = requireNotNull(s.lost(initial, 1000, "Bluetooth disconnected"))
        assertTrue(s.beginRetry(retry.token))
        assertNull(s.lost(retry.token, 42_000, "MTU timeout"))
        assertFalse(s.isCurrent(retry.token))
    }

    @Test fun manualDisconnectInvalidatesPendingRetryAndLateApproval() {
        val s = ReconnectSession()
        val old = s.begin()
        assertTrue(s.connected(old, 0))
        val pending = requireNotNull(s.lost(old, 10))
        s.stop()
        assertFalse(s.beginRetry(pending.token))
        assertFalse(s.connected(old, 20))
        assertFalse(s.connected(pending.token, 20))
        val replacement = s.begin()
        assertTrue(s.connected(replacement, 30))
    }

    @Test fun onlyStableRecoveryRefreshesRetryBudget() {
        val s = ReconnectSession()
        val original = s.begin()
        assertTrue(s.connected(original, 0))
        val first = requireNotNull(s.lost(original, 100))
        assertTrue(s.beginRetry(first.token))
        assertTrue(s.connected(first.token, 1_100))
        val second = requireNotNull(s.lost(first.token, 1_200))
        assertEquals(3_000L, second.delayMs)
        assertTrue(s.beginRetry(second.token))
        assertTrue(s.connected(second.token, 4_200))
        assertEquals(1_000L, requireNotNull(s.lost(second.token, 24_200)).delayMs)
    }
}
