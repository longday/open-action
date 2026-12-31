package io.longday.openaction.rsdk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchPaceTest {
    @Test fun checksOftenAtFirstThenOnceAMinute() {
        val pace = SearchPace(1_000L)
        assertTrue(pace.probe("a", 1_000L))
        assertFalse(pace.probe("a", 20_999L))
        assertTrue(pace.probe("b", 20_999L))
        assertTrue(pace.probe("a", 21_000L))
        val later = 1_000L + SearchPace.QUICK_MS
        assertTrue(pace.probe("a", later))
        assertFalse(pace.probe("a", later + 59_999L))
        assertTrue(pace.probe("a", later + 60_000L))
    }

    @Test fun endsAfterTwelveHours() {
        val pace = SearchPace(5L)
        assertFalse(pace.expired(5L + 12 * 3_600_000L - 1))
        assertTrue(pace.expired(5L + 12 * 3_600_000L))
    }
}
