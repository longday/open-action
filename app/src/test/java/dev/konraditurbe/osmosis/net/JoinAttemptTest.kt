package dev.konraditurbe.osmosis.net

import org.junit.Assert.*
import org.junit.Test

class JoinAttemptTest {
    @Test fun silenceExpiresOnceAndLateAvailabilityCannotBind() {
        var timeouts = 0
        val attempt = JoinAttempt<String> { timeouts++ }
        attempt.deadline.run()
        attempt.deadline.run()
        assertEquals(1, timeouts)
        assertFalse(attempt.available("late"))
        assertFalse(attempt.unavailable())
    }

    @Test fun onlyBoundNetworkCanReportLossAndReleasedRequestsNeverBind() {
        val attempt = JoinAttempt<String> { fail("deadline after binding") }
        assertTrue(attempt.available("camera"))
        attempt.deadline.run()
        assertFalse(attempt.lost("home"))
        assertFalse(attempt.unavailable())
        assertTrue(attempt.lost("camera"))
        assertFalse(attempt.lost("camera"))
        val cancelled = JoinAttempt<String> { fail("deadline after release") }
        cancelled.close()
        cancelled.deadline.run()
        assertFalse(cancelled.available("stale camera"))
    }
}
