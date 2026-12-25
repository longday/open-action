package io.longday.openaction.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadRateTest {
    private val rate = DownloadRate()

    @Test fun resumedOffsetIsNotCountedAsNewData() {
        assertNull(rate.sample(500_000_000, 0))
        assertNull(rate.sample(502_000_000, 500))
        assertEquals(4_000_000L, rate.sample(505_000_000, 1_250))
        assertEquals(1_000_000L, rate.sample(506_000_000, 2_250))
    }

    @Test fun pauseAndRangeRestartDiscardOldSamples() {
        rate.sample(100, 0)
        assertNull(rate.sample(300, 4_000))
        assertEquals(100L, rate.sample(400, 5_000))
        rate.sample(800, 5_500)
        assertNull(rate.sample(500, 6_000))
        assertEquals(200L, rate.sample(700, 7_000))
    }

    @Test fun nextFileStartsFreshEvenAtALargerOffset() {
        rate.sample(20, 0)
        rate.reset()
        assertNull(rate.sample(1_000, 1_200))
        assertEquals(50L, rate.sample(1_050, 2_200))
    }
}
