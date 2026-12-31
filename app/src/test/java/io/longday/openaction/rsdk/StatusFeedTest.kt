package io.longday.openaction.rsdk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusFeedTest {
    @Test fun sustainedRejectionAfterSilenceRequiresRecovery() {
        val feed = StatusFeed()
        feed.received(1000, numeric = true)
        assertFalse(feed.needsPoll(3000))
        assertTrue(feed.needsPoll(4000))
        for (time in 4000L..13000L step 1500L) assertFalse(feed.stalled(time, false))
        assertTrue(feed.stalled(14500, false))
    }

    @Test fun telemetryOrAcceptedWriteBreaksTheFailureStreak() {
        val feed = StatusFeed()
        assertFalse(feed.stalled(1000, false))
        feed.received(9000, numeric = true)
        assertFalse(feed.stalled(12000, false))
        assertFalse(feed.stalled(19000, true))
        assertFalse(feed.stalled(23000, false))
    }

    @Test fun cameraThatStopsAnsweringPollsIsSilentUntilItReports() {
        val feed = StatusFeed()
        feed.received(1000, numeric = true)
        repeat(2) { feed.stalled(4000L + it * 1000, true) }
        assertFalse(feed.silent)
        feed.received(14_000, numeric = false)
        repeat(2) { feed.stalled(17_000L + it * 1000, true) }
        assertFalse(feed.silent)
        feed.stalled(19_000, true)
        assertTrue(feed.silent)
    }

    @Test fun textModeDoesNotHideAMissingRecordingState() {
        val feed = StatusFeed()
        feed.received(1000, numeric = true)
        for (time in 2000L..20_000L step 1000) {
            feed.received(time, numeric = false)
            if (time > 3000) assertTrue(feed.needsPoll(time + 100))
            feed.stalled(time + 100, true)
            assertFalse(feed.silent)
        }
        feed.received(21_000, numeric = true)
        assertFalse(feed.needsPoll(22_000))
    }

    @Test fun sleepingPhoneOrTextOnlySessionDoesNotMakeTheCameraSilent() {
        val feed = StatusFeed()
        feed.received(1000, numeric = true)
        feed.stalled(3_600_000, true)
        assertFalse(feed.silent)
        val textOnly = StatusFeed()
        textOnly.received(1000, numeric = false)
        repeat(20) { textOnly.stalled(4000L + it * 1500, true) }
        assertFalse(textOnly.silent)
    }
}
