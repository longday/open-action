package io.longday.openaction.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GattSetupTest {
    private val events = mutableListOf<String>()
    private val attempts = mutableListOf<GattSetup.Attempt>()
    private val clock = mutableMapOf<Runnable, Long>()
    private fun request(camera: String = "A") = GattSetup(
        schedule = { timer, delay -> check(clock.put(timer, delay) == null) },
        unschedule = { clock.remove(it) },
        open = { attempts.add(it); events.add("open $camera") },
        release = { events.add("close $camera") },
        ready = { events.add("ready $camera") },
        failed = { events.add("failed $camera: $it") },
        disconnected = { events.add("lost $camera") },
        log = {},
    ).also { it.start() }

    private fun expire() {
        val timer = clock.keys.single()
        clock.remove(timer)
        timer.run()
    }

    private fun GattSetup.Attempt.negotiate() {
        connected { true }
        mtu { true }
        services { notificationsEnabled(arm = false) }
    }

    @Test fun connection133ThenSuccessRunsOriginalOperationOnceEvenWhenOldCallbacksRace() {
        request()
        val first = attempts.single()
        first.dropped(133)
        first.negotiate()
        first.dropped(22)
        assertEquals(listOf("open A", "close A"), events)
        assertTrue(clock.values.single() in 1L until 12_000L)
        expire()
        assertEquals(12_000L, clock.values.single())
        val next = attempts.last()
        next.negotiate()
        next.negotiate()
        next.run() // deadline already dequeued at the moment readiness won
        assertTrue(clock.isEmpty())
        next.dropped(22)
        next.dropped(22)
        assertEquals(listOf("open A", "close A", "open A", "ready A", "close A", "lost A"), events)
    }

    @Test fun status22DuringMtuThenFailedDiscoveryIncludesPlatformStatus() {
        request()
        attempts.single().apply { connected { true }; dropped(22) }
        attempts.last().apply {
            connected { true }
            mtu { true }
            services(133) { error("discovery failed") }
        }
        assertEquals("failed A: DISCOVERY status=133", events.last())
        assertEquals(2, attempts.size)
    }

    @Test fun rejectedMtuAndDiscoveryDoNotWaitForCallbacks() {
        request()
        attempts.single().connected { false }
        attempts.last().apply { connected { true }; mtu { false } }
        assertEquals("failed A: DISCOVERY rejected", events.last())
        assertTrue(clock.isEmpty())
    }

    @Test fun failedMtuNeverStartsDiscoveryAndPermissionDenialIsTerminal() {
        request()
        attempts.single().apply {
            connected { true }
            mtu(22) { error("unconfirmed MTU") }
        }
        attempts.last().connected { throw SecurityException("private device address") }
        assertEquals("failed A: MTU permission denied", events.last())
        assertTrue(clock.isEmpty())
    }

    @Test fun authorizationFailureIsNotMistakenForLinkTimeout() {
        request()
        attempts.single().apply {
            connected { true }
            mtu { true }
            services { operationFailed(8) }
        }
        assertEquals(listOf("open A", "close A", "failed A: NOTIFICATIONS status=8"), events)
    }

    @Test fun explicitRetryAfterExhaustionStartsOnlyTheNewOperation() {
        request()
        val old = attempts.single()
        old.dropped(133)
        expire()
        val last = attempts.last()
        last.dropped(133)
        assertTrue(clock.isEmpty())
        request()
        old.negotiate()
        last.negotiate()
        attempts.last().negotiate()
        assertEquals(listOf("open A", "close A", "open A", "close A",
            "failed A: CONNECT disconnected status=133", "open A", "ready A"), events)
    }

    @Test fun leavingFilesDuringBackoffCannotReopenTheOldCamera() {
        val a = request()
        val first = attempts.single()
        first.dropped(133)
        val queued = clock.keys.single()
        a.close()
        assertTrue(clock.isEmpty())
        request("B")
        queued.run() // already dequeued when the owner cancelled
        first.dropped(133)
        attempts.last().negotiate()
        assertEquals(listOf("open A", "close A", "open B", "ready B"), events)
        assertTrue(clock.isEmpty())
    }

    @Test fun cancellationBeforeFirstTimeoutNeverStartsAnotherLink() {
        val request = request()
        val former = attempts.single()
        request.close()
        former.dropped(133)
        former.run()
        former.negotiate()
        assertEquals(listOf("open A", "close A"), events)
        assertTrue(clock.isEmpty())
    }

    @Test fun permissionFailureOnFirstAttemptNeverReconnects() {
        request()
        attempts.single().connected { throw SecurityException() }
        assertEquals(listOf("open A", "close A", "failed A: MTU permission denied"), events)
    }

    @Test fun cancellingAndReplacingCameraInvalidatesTimeoutAndPendingApproval() {
        val a = request()
        val old = attempts.single()
        old.connected { true }
        old.mtu { true }
        old.services { old.notificationsEnabled(arm = true) }
        a.close()
        request("B")
        old.armed(0)
        old.dropped(22)
        old.run()
        assertFalse(old.active)
        attempts.last().negotiate()
        assertEquals(listOf("open A", "close A", "open B", "ready B"), events)
    }

    @Test fun offloadArmAndApprovalAreNotRepeatedAfterReadiness() {
        request()
        val link = attempts.single()
        link.connected { true }
        link.mtu { true }
        link.services { link.notificationsEnabled(arm = true) }
        link.armed(0)
        link.armed(0)
        link.dropped(22)
        assertEquals(listOf("open A", "ready A", "close A", "lost A"), events)
    }

    @Test fun linkUpReplacesConnectDeadlineOnceAndSlowMtuCanFinishSetup() {
        request()
        assertEquals(12_000L, clock.values.single())
        val link = attempts.single()
        link.connected { true }
        assertEquals(40_000L, clock.values.single())
        clock[link] = 10_000L // MTU arrived after 30 seconds
        link.connected { error("duplicate connection restarted setup") }
        link.mtu { true }
        assertEquals(10_000L, clock.values.single())
        link.services { link.notificationsEnabled(arm = true) }
        assertEquals(10_000L, clock.values.single())
        link.armed(0)
        assertTrue(clock.isEmpty())
        assertEquals(listOf("open A", "ready A"), events)
    }

    @Test fun silentMtuIsTerminalUntilManualRetry() {
        request()
        val first = attempts.single()
        first.connected { true }
        expire()
        first.mtu { error("late MTU started discovery") }
        assertTrue(clock.isEmpty())
        assertEquals(listOf("open A", "close A", "failed A: MTU timeout"), events)
        request()
        attempts.last().negotiate()
        assertEquals("ready A", events.last())
    }

    @Test fun connectionTimeoutStillRetriesAndDiscoveryTimeoutReportsItsStage() {
        request()
        expire()
        assertEquals(12_000L, clock.values.single())
        val next = attempts.last()
        next.connected { true }
        next.mtu { true }
        expire()
        next.services { error("late discovery started pairing") }
        assertEquals(listOf("open A", "close A", "open A", "close A", "failed A: DISCOVERY timeout"), events)
        assertTrue(clock.isEmpty())
    }
}
