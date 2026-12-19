package dev.konraditurbe.osmosis.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class PhoneLeanTest {
    private fun PhoneLean.at(t: Long, degrees: Double, now: Long = t, reliable: Boolean = true) {
        val radians = Math.toRadians(degrees)
        sample(t, now, -9.81 * sin(radians), 9.81 * cos(radians), 0.0, reliable)
    }

    @Test fun directionMatchesTopEdgeMovingRightOrLeft() {
        val lean = PhoneLean()
        lean.at(0, 25.0)
        assertEquals(25.0, lean.reading(0).roll!!, 0.001)
        lean.at(300, -35.0)
        assertEquals(-35.0, lean.reading(300).roll!!, 0.001)
    }

    @Test fun smoothingCrossesTheSeamWithoutJumpingToUpright() {
        val lean = PhoneLean()
        lean.at(0, 179.0)
        lean.at(50, -179.0)
        assertTrue(abs(lean.reading(50).roll!!) > 178)
    }

    @Test fun zeroIsCircularAndNeedsContinuousStability() {
        val lean = PhoneLean()
        lean.at(0, 170.0)
        lean.beginZero(0)
        for (t in 50L..650L step 50L) lean.at(t, if (t % 100 == 0L) 160.0 else -160.0)
        assertFalse(lean.reading(650).calibrated)
        for (t in 1_000L..1_650L step 50L) lean.at(t, if (t % 100 == 0L) 179.0 else -179.0)
        val zero = lean.reading(1_650)
        assertTrue(zero.calibrated)
        assertFalse(zero.zeroing)
        assertEquals(0.0, zero.roll!!, 0.001)
        lean.at(2_000, -168.0)
        assertEquals(12.0, lean.reading(2_000).roll!!, 0.1)
    }

    @Test fun invalidDelayedAndOutOfOrderDataDoNotBecomePeaks() {
        val lean = PhoneLean()
        assertEquals(PhoneLean.Quality.WAITING, lean.reading(0).quality)
        lean.at(100, 0.0)
        lean.startOrResetRide(100)
        lean.sample(150, 150, 0.01, 0.01, 9.81, true)
        assertEquals(PhoneLean.Quality.POOR, lean.reading(150).quality)
        lean.at(160, 90.0, reliable = false)
        lean.at(700, 90.0, now = 1_201)
        lean.at(150, -80.0, now = 160)
        lean.at(500, 80.0, now = 180)
        val stale = lean.reading(700)
        assertEquals(PhoneLean.Quality.STALE, stale.quality)
        assertNull(stale.roll)
        assertNull(stale.rightMax)
        assertNull(stale.leftMax)
    }

    @Test fun rideResetsExplicitlyAndSuspensionPreservesPeaksWithoutInventingAReading() {
        val lean = PhoneLean()
        lean.at(0, 45.0)
        assertNull(lean.reading(0).rightMax)
        lean.startOrResetRide(0)
        lean.at(300, -20.0)
        lean.at(600, 40.0)
        lean.beginZero(600)
        assertFalse(lean.reading(600).zeroing)
        lean.suspendUpdates()
        assertNull(lean.reading(900).roll)
        assertEquals(20.0, lean.reading(900).leftMax!!, 0.001)
        assertEquals(40.0, lean.reading(900).rightMax!!, 0.001)
        lean.at(1_000, 0.0)
        lean.startOrResetRide(1_000)
        assertNull(lean.reading(1_000).leftMax)
        assertNull(lean.reading(1_000).rightMax)
        lean.stopRide()
        lean.at(1_300, 25.0)
        assertFalse(lean.reading(1_300).riding)
        assertNull(lean.reading(1_300).rightMax)
    }
}
