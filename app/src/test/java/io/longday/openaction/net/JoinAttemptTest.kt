package io.longday.openaction.net

import android.net.wifi.WifiManager
import org.junit.Assert.*
import org.junit.Test

class JoinAttemptTest {
    @Test fun onlyExplicitAuthenticationFailurePointsToCredentials() {
        assertEquals(ApJoiner.Failure.AUTHENTICATION,
            ApJoiner.Failure.fromAndroid(WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_AUTHENTICATION))
        assertEquals(ApJoiner.Failure.NOT_FOUND,
            ApJoiner.Failure.fromAndroid(WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_NOT_FOUND))
        assertEquals(ApJoiner.Failure.CANCELLED,
            ApJoiner.Failure.fromAndroid(WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_USER_REJECT))
        for (reason in listOf(WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_NO_RESPONSE,
            WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_ASSOCIATION,
            WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_IP_PROVISIONING, -1)) {
            assertEquals(ApJoiner.Failure.UNKNOWN, ApJoiner.Failure.fromAndroid(reason))
        }
    }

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
