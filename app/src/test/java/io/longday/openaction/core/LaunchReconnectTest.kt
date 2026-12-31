package io.longday.openaction.core

import org.junit.Assert.*
import org.junit.Test

class LaunchReconnectTest {
    private val a = "AA:00:00:00:00:01"
    private val b = "BB:00:00:00:00:02"
    private val c = "CC:00:00:00:00:03"

    @Test fun recoveryFollowsAddressesAndIgnoresReplacedOrRemovedAttempts() {
        val recovery = LaunchReconnect.Recovery()
        val first = recovery.begin(a, true)!!
        val second = recovery.begin(b, true)!!
        recovery.fail(second)
        val replacement = recovery.begin(a, true)!!
        recovery.fail(first)
        assertEquals(listOf(b), listOf(b, a).filter(recovery::failed))
        recovery.fail(replacement)
        assertEquals(listOf(a, b), listOf(a, b).filter(recovery::failed))
        recovery.clear(b)
        recovery.fail(second)
        assertEquals(listOf(a), listOf(b, a).filter(recovery::failed))
        recovery.begin(a, false)
        recovery.fail(replacement)
        assertFalse(recovery.failed(a))
    }
    @Test fun failedAutoConnectDelaysRescanOnlyUntilTheOriginalDeadline() {
        val recovery = LaunchReconnect.Recovery()
        val attempt = recovery.begin(a, true)!!
        recovery.fail(attempt, 100L)
        assertEquals(5_000L, recovery.watchDelayMs(setOf(a), 100L))
        assertEquals(0L, recovery.watchDelayMs(setOf(b), 100L))
        assertEquals(2_000L, recovery.watchDelayMs(setOf(a), 3_100L))
        assertEquals(0L, recovery.watchDelayMs(setOf(a), 5_100L))
        assertTrue(recovery.failed(a))
        recovery.begin(a, false)
        assertEquals(0L, recovery.watchDelayMs(setOf(a), 5_101L))
    }

    @Test fun backgroundSearchLeavesDisconnectedAndSleepingCamerasAlone() {
        val presence = LaunchReconnect.Presence()
        assertTrue(presence.searchable(a))
        presence.hold(a)
        assertFalse(presence.searchable(a))
        presence.sleep(a)
        assertTrue(presence.searchable(a))
        presence.rest(a)
        assertFalse(presence.searchable(a))
        presence.clear(a)
        assertTrue(presence.searchable(a))
    }

    @Test fun onlyFreshSightingsCanStartAnIdleConnection() {
        val presence = LaunchReconnect.Presence()
        assertEquals(emptyList<String>(), presence.complete(listOf(a), setOf(b)))
        assertEquals(listOf(b, a), presence.complete(listOf(b, a), setOf(a, b, c)))
        assertEquals(emptyList<String>(), presence.complete(emptyList(), setOf(a)))
    }

    @Test fun disconnectWaitsForThreeConsecutiveMissesAndDoesNotBlockOtherCameras() {
        val presence = LaunchReconnect.Presence()
        presence.hold(a)
        repeat(2) { presence.complete(listOf(a, b), emptySet()) }
        assertEquals(listOf(b), presence.complete(listOf(a, b), setOf(a, b)))
        repeat(2) { presence.complete(listOf(a), emptySet()) }
        assertFalse(presence.allowed(a))
        presence.interrupt()
        presence.complete(listOf(a), emptySet())
        assertFalse(presence.allowed(a))
        repeat(2) { assertTrue(presence.complete(listOf(a), emptySet()).isEmpty()) }
        assertEquals(listOf(a), presence.complete(listOf(a), setOf(a)))
    }

    @Test fun switchedOffCameraIsProbedInsteadOfConnectedUntilItAnswers() {
        val presence = LaunchReconnect.Presence()
        presence.sleep(a)
        repeat(4) { assertEquals(listOf(b), presence.complete(listOf(a, b), setOf(a, b))) }
        assertNull(presence.toProbe(listOf(a, b), setOf(b)))
        assertNull(presence.toProbe(listOf(b), setOf(a, b)))
        assertEquals(a, presence.toProbe(listOf(a, b), setOf(a, b)))
        presence.clear(a)
        assertNull(presence.toProbe(listOf(a), setOf(a)))
        assertEquals(listOf(a), presence.complete(listOf(a), setOf(a)))
    }

    @Test fun deliberateDisconnectIsNeverProbed() {
        val presence = LaunchReconnect.Presence()
        presence.sleep(a)
        presence.hold(a)
        assertNull(presence.toProbe(listOf(a), setOf(a)))
        assertFalse(presence.allowed(a))
    }

    @Test fun stoppingBothDoesNotMakeOneDisappearanceReleaseTheOther() {
        val presence = LaunchReconnect.Presence()
        listOf(a, b).forEach(presence::hold)
        repeat(3) { assertTrue(presence.complete(listOf(a, b), setOf(b)).isEmpty()) }
        assertEquals(listOf(a), presence.complete(listOf(a, b), setOf(a, b)))
        presence.clear(b)
        assertTrue(presence.allowed(b))
    }

    @Test fun noImplicitOptIn() {
        assertEquals(emptyList<String>(), LaunchReconnect.targets(listOf(a, b), emptySet()))
    }

    @Test fun savedOrderWinsAndUnlistedEntriesAreNotReconnected() {
        assertEquals(listOf(b, a), LaunchReconnect.targets(listOf(b, a), setOf(a, b, c)))
    }

    @Test fun duplicateAndMalformedEntriesNeverUseSlots() {
        assertEquals(listOf(a, b), LaunchReconnect.targets(
            listOf(a.lowercase(), a, "bad", b, c), setOf(a, b.lowercase(), "bad", c),
        ))
    }

    @Test fun optInIsExplicitAndBounded() {
        assertEquals(setOf(a), LaunchReconnect.toggled(emptySet(), a.lowercase()))
        assertNull(LaunchReconnect.toggled(setOf(a, b), c))
        assertNull(LaunchReconnect.toggled(emptySet(), "not a device"))
        assertEquals(setOf(b), LaunchReconnect.toggled(setOf(a.lowercase(), b), a))
    }

    @Test fun resumeAndRecreationCannotReplayLaunch() {
        val initial = LaunchReconnect.Once()
        assertTrue(initial.consume())
        assertFalse(initial.consume())
        assertFalse(LaunchReconnect.Once(initial.consumed).consume())
        assertTrue(LaunchReconnect.Once().consume())
    }

    @Test fun returnNeedsAFreshHitAndNeverCutsOffTheSecondCamera() {
        val presence = LaunchReconnect.Presence()
        assertFalse(presence.ready(setOf(a), emptySet()))
        assertTrue(presence.ready(setOf(a), setOf(a)))
        assertFalse(presence.ready(setOf(a, b), setOf(a)))
        assertTrue(presence.ready(setOf(a, b), setOf(a, b)))
        presence.hold(a)
        assertFalse(presence.ready(setOf(a), setOf(a)))
        assertTrue(presence.ready(setOf(a, b), setOf(a, b)))
        assertEquals(listOf(b), presence.complete(listOf(a, b), setOf(a, b)))
    }
}
