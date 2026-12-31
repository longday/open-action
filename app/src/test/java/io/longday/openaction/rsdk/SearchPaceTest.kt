package io.longday.openaction.rsdk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchPaceTest {
    @Test fun slowsDownAfterThreeHoursButNeverStops() {
        val pace = SearchPace(1_000L)
        assertTrue(pace.probe("a", 1_000L))
        assertTrue(pace.probe("a", 1_001L))
        val later = 1_000L + 3 * 3_600_000L
        assertTrue(pace.probe("a", later - 1))
        assertTrue(pace.probe("a", later))
        assertFalse(pace.probe("a", later + 19_999L))
        assertTrue(pace.probe("b", later + 19_999L))
        assertTrue(pace.probe("a", later + 20_000L))
        assertTrue(pace.probe("a", later + 30 * 24 * 3_600_000L))
    }
}
