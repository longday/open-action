package io.longday.openaction.rsdk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchPaceTest {
    private val pace = SearchPace(1_000L)
    private val later = 1_000L + 3 * 3_600_000L

    private fun check(address: String, now: Long) = pace.probe(address, now) { true }

    @Test fun slowsDownAfterThreeHoursButNeverStops() {
        assertTrue(check("a", 1_000L))
        assertTrue(check("a", 1_001L))
        assertTrue(check("a", later - 20_000L))
        assertTrue(check("a", later))
        assertFalse(check("a", later + 19_999L))
        assertTrue(check("a", later + 20_000L))
        assertTrue(check("a", later + 30 * 24 * 3_600_000L))
    }

    @Test fun aWaitingLinkOutlastsTheOneAndroidStillHolds() {
        assertTrue(pace.pause(1_000L) > 4_000L)
        assertTrue(pace.pause(later) >= 20_000L)
    }

    @Test fun aCameraRefusedDuringAnotherCheckKeepsItsTurn() {
        assertTrue(check("a", later))
        assertFalse(pace.probe("b", later) { false })
        assertTrue(check("b", later + 7_000L))
        assertFalse(check("b", later + 26_999L))
        assertTrue(check("a", later + 20_000L))
    }
}
