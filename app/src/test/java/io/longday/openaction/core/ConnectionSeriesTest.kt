package io.longday.openaction.core

import io.longday.openaction.core.ConnectionSeries.Interval
import io.longday.openaction.core.ConnectionSeries.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionSeriesTest {
    @Test fun reconnectExcludesTheGapAndDoesNotCloseTheOtherCamera() {
        val sessions = ConnectionSeries.Sessions()
        sessions.begin("A", 100_000, 1000)
        sessions.begin("B", 101_000, 2000)
        val first = sessions.sample("A", 4000, closing = true)!!
        assertEquals(Interval(100_000, 103_000, State.CLOSED), first)
        assertNull(sessions.sample("A", 5500, closing = true))
        sessions.begin("A", 106_000, 7000)
        val second = sessions.sample("A", 8000)!!
        assertEquals(Interval(106_000, 107_000, State.ACTIVE), second)
        assertEquals(4000L, listOf(first, second).sumOf { it.overlap(0, 107_000) })
        assertEquals(Interval(101_000, 107_000, State.ACTIVE), sessions.sample("B", 8000))
    }

    @Test fun totalsClipAtBothEndsWithoutChangingTheReportedSession() {
        val session = Interval(10_000, 80_000, State.CLOSED)
        assertEquals(60_000L, session.overlap(15_000, 75_000))
        assertEquals(0L, session.overlap(80_000, 100_000))
        assertEquals(0L, session.overlap(0, 10_000))
        assertEquals(5000L, session.overlap(75_000, 90_000))
    }

    @Test fun aCheckpointDoesNotExtendThroughProcessDowntime() {
        val sessions = ConnectionSeries.Sessions()
        sessions.begin("A", 10_000, 2000)
        val checkpoint = sessions.sample("A", 12_000)!!
        val restarted = ConnectionSeries.Sessions()
        assertNull(restarted.sample("A", 55_000))
        assertEquals(10_000L, checkpoint.overlap(0, 65_000))
    }
}
