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
        val fix = gaps.estimate(2_000, 500)!!
        assertEquals(50.00025, fix.lat, 1e-9)
        assertEquals(10.0, fix.lon, 1e-9)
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
        val fix = gaps(GpsFix(0.0, 179.9995, 0), GpsFix(0.0, -179.9985, 4_000)).estimate(2_000, 500)!!
        assertEquals(-179.9995, fix.lon, 1e-9)
    }

    @Test fun waitsOnlyWhenALaterFixCanHelp() {
        val silent = track(2_000, 60_000)
        assertFalse(gaps().needsLater(silent, false))
        assertTrue(gaps(before).needsLater(silent, false))
        assertFalse(gaps(before, GpsFix(50.0, 10.0, 61_000)).needsLater(silent, false))
        // A whole video uses its own fix. Its last part may have none.
        val early = track(0, 60_000, before)
        assertFalse(gaps(before).needsLater(early, false))
        assertTrue(gaps(before).needsLater(early, true))
        assertFalse(gaps(GpsFix(50.0, 10.0, 57_000)).needsLater(track(0, 60_000, GpsFix(50.0, 10.0, 57_000)), true))
    }
}
