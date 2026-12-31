package io.longday.openaction.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartAxisTest {
    @Test fun everyWindowGetsAReadableNumberOfTimes() {
        for (window in BatterySeries.windows) {
            val end = 1_798_703_943_814
            val times = ChartAxis.times(end - window, end, ChartAxis.step(window), 3 * 3_600_000)
            assertTrue("$window: $times", times.size in 4..7)
            assertTrue(times.all { it in end - window..end })
        }
    }

    @Test fun daysStartAtLocalMidnight() {
        val day = 86_400_000L
        assertEquals(listOf(day - 10_800_000), ChartAxis.times(0, day, day, 10_800_000))
        assertEquals(listOf(18_000_000L), ChartAxis.times(0, day - 1, day, -18_000_000))
    }

    @Test fun valuesCoverTheDataWithRoundSteps() {
        for ((min, max) in listOf(107.2 to 107.2, 107.0 to 107.05, 0.0 to 0.0, 12.3 to 118.9, 99.7 to 107.2, 0.4 to 953.0)) {
            val values = ChartAxis.values(min, max)
            assertTrue("$min..$max: $values", values.size in 2..5 && values.first() <= min + 1e-6 && values.last() >= max - 1e-6)
        }
        assertEquals(listOf(0.0, 50.0, 100.0, 150.0), ChartAxis.values(12.3, 118.9))
    }
}
