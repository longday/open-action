package io.longday.openaction.rsdk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusFeedTest {
    @Test fun sustainedRejectionAfterSilenceRequiresRecovery() {
        val feed = StatusFeed()
        feed.received(1000)
        assertFalse(feed.needsPoll(3000))
        assertTrue(feed.needsPoll(4000))
        for (time in 4000L..13000L step 1500L) assertFalse(feed.stalled(time, false))
        assertTrue(feed.stalled(14500, false))
    }

    @Test fun telemetryOrAcceptedWriteBreaksTheFailureStreak() {
        val feed = StatusFeed()
        assertFalse(feed.stalled(1000, false))
        feed.received(9000)
        assertFalse(feed.stalled(12000, false))
        assertFalse(feed.stalled(19000, true))
        assertFalse(feed.stalled(23000, false))
    }
}
