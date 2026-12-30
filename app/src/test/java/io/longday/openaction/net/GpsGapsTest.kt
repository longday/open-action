package io.longday.openaction.net

import org.junit.Assert.*
import org.junit.Test

class GpsGapsTest {
    // 0.001 degrees of latitude are about 111 m.
    private val before = GpsFix(50.0, 10.0, 1_000)
    private val after = GpsFix(50.001, 10.0, 5_000)

    private fun gaps(vararg fixes: GpsFix) = GpsGaps().apply { fixes.forEach(::add) }
    private fun track(start: Long, end: Long, vararg fixes: GpsFix) = DjiLocationCopy.Track(start, end, fixes.toList())

    @Test fun placesByTimeBetweenTheNearestFixes() {
        val gaps = gaps(GpsFix(40.0, 0.0, 0), after, before, GpsFix(60.0, 0.0, 9_000))
        val tag = gaps.estimate(2_000, 500)!!
        assertEquals("+50.00025+010.00000+0.000/", tag.text)
        assertEquals("Estimated by Open Action between two GPS points 112 m apart", tag.note)
    }

    @Test fun limitAppliesToTheDistanceBetweenTheFixes() {
        assertNotNull(gaps(before, after).estimate(2_000, 112))
        assertNull(gaps(before, after).estimate(2_000, 111))
    }

    @Test fun oneSideIsNotEnough() {
        assertNull(gaps(before).estimate(2_000, 100_000))
        assertNull(gaps(after).estimate(2_000, 100_000))
    }

    @Test fun crossesThe180thMeridianTheShortWay() {
        val tag = gaps(GpsFix(0.0, 179.9995, 0), GpsFix(0.0, -179.9985, 4_000)).estimate(2_000, 500)!!
        assertEquals("+00.00000-179.99950+0.000/", tag.text)
    }

    @Test fun waitsOnlyWhenALaterFixCanHelp() {
        val silent = track(2_000, 60_000)
        assertFalse(gaps().needsLater(silent, 2_000))
        assertTrue(gaps(before).needsLater(silent, 2_000))
        assertFalse(gaps(before, GpsFix(50.0, 10.0, 61_000)).needsLater(silent, 2_000))
    }

    @Test fun shortLastPartWithoutItsOwnFixWaits() {
        val own = GpsFix(50.0, 10.0, 17_000)
        val recording = track(0, 20_000, own)
        assertTrue(gaps(own).needsLater(recording, 18_000))
        assertFalse(gaps(own).needsLater(recording, 17_000))
        // Kept whole, it uses its own fix.
        assertFalse(gaps(own).needsLater(recording, 0))
    }
}
