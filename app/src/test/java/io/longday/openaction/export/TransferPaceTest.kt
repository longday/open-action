package io.longday.openaction.export

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferPaceTest {
    private val mb = 1_000_000L
    private var now = 5_000L
    private val pace = TransferPace { now }

    @Test fun earlierBytesAndPausesDoNotChangeTheSpeed() {
        pace.skip(400 * mb)
        now += 10_000
        runBlocking { pace.pause { now += 60_000 } }
        now += 10_000
        // 200 MB in 20 s, 400 MB more to copy.
        assertEquals(40_000L, pace.leftMs(600 * mb, 1000 * mb))
        assertEquals(20_000L, pace.spentMs)
    }

    @Test fun noEstimateBeforeTheSpeedIsKnown() {
        now += 9_999
        assertEquals(0L, pace.leftMs(500 * mb, 1000 * mb))
        now += 1
        assertEquals(10_000L, pace.leftMs(500 * mb, 1000 * mb))
        assertEquals(0L, pace.leftMs(199 * mb, 1000 * mb))
        pace.skip(301 * mb)
        assertEquals(0L, pace.leftMs(500 * mb, 1000 * mb))
    }
}
