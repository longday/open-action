package dev.konraditurbe.osmosis.core

import org.junit.Assert.*
import org.junit.Test

class LaunchReconnectTest {
    private val a = "AA:00:00:00:00:01"
    private val b = "BB:00:00:00:00:02"
    private val c = "CC:00:00:00:00:03"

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
}
