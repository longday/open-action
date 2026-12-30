package io.longday.openaction.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransferSpeedTest {
    private var now = 1_000L
    private val speed = TransferSpeed { now }

    @Test fun followsTheLastSecondsAndFallsToZeroInAStall() {
        assertNull(speed.sample(0))
        var copied = 0L
        repeat(10) { now += 1_000; copied += 30_000_000; assertEquals(30_000_000L, speed.sample(copied)) }
        // The older, faster seconds leave the window.
        val slower = List(5) { now += 1_000; copied += 10_000_000; speed.sample(copied) }
        assertEquals(10_000_000L, slower.last())
        val stalled = List(5) { now += 1_000; speed.sample(copied) }
        assertEquals(8_000_000L, stalled.first())
        assertEquals(0L, stalled.last())
    }
}
