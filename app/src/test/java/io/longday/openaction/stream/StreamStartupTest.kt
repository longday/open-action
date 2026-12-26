package io.longday.openaction.stream

import io.longday.openaction.stream.StreamStartup.State
import io.longday.openaction.stream.StreamStep.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamStartupTest {
    @Test fun approvalWaitAndRetriesStayInPairing() {
        val run = StreamStartup("A", true, 100)
        assertEquals(50L, run.elapsed(BLUETOOTH, 150))
        assertTrue(run.advance(PAIRING, 200))
        assertTrue(run.advance(PAIRING, 300, approval = true))
        assertTrue(run.awaitingApproval)
        assertFalse(run.advance(PAIRING, 600, approval = true))
        assertFalse(run.advance(PAIRING, 900))
        assertFalse(run.advance(WIFI, 1000))
        assertEquals(100L, run.elapsed(BLUETOOTH, 1200))
        assertEquals(1000L, run.elapsed(PAIRING, 1200))
        assertEquals(1100L, run.total(1200))
        assertNull(run.elapsed(PREPARATION, 1200))
        assertTrue(run.advance(PREPARATION, 1400))
        assertFalse(run.awaitingApproval)
        assertFalse(run.advance(PAIRING, 1450, approval = true))
        assertEquals(1200L, run.elapsed(PAIRING, 1600))
        assertEquals(State.CURRENT, run.stateOf(PREPARATION))
    }

    @Test fun onlyApplicableStepsRunAndOnlyStartAcknowledgementCompletesSetup() {
        for (eis in listOf(true, false)) {
            val run = StreamStartup("Studio", eis, 0)
            assertEquals(eis, STABILIZATION in run.steps)
            run.advance(PAIRING, 10)
            run.advance(PREPARATION, 20)
            run.advance(WIFI, 30)
            assertEquals(eis, run.advance(STABILIZATION, 40))
            run.advance(CONFIGURATION, 50)
            run.acknowledgeStart(55)
            assertTrue(run.running)
            run.advance(START_ACK, 60)
            assertEquals(State.CURRENT, run.stateOf(START_ACK))
            assertEquals(if (eis) 10L else 20L, run.elapsed(WIFI, 70))
            run.acknowledgeStart(80)
            // A later disconnection or Stop cannot change what the camera acknowledged.
            run.fail(150)
            run.cancel(200)
            assertFalse(run.running)
            assertTrue(run.steps.all { run.stateOf(it) == State.COMPLETE })
            assertEquals(20L, run.elapsed(START_ACK, 300))
            assertEquals(80L, run.total(300))
        }
    }

    @Test fun failedJoinRetainsInterruptedStepAndLaterStepsRemainPending() {
        val run = StreamStartup("Home", true, 10)
        run.advance(PAIRING, 20)
        run.advance(PREPARATION, 30)
        run.advance(WIFI, 40)
        assertFalse(run.advance(WIFI, 500))
        run.fail(1000)
        assertFalse(run.advance(STABILIZATION, 1100))
        assertEquals(State.COMPLETE, run.stateOf(PREPARATION))
        assertEquals(State.FAILED, run.stateOf(WIFI))
        assertEquals(960L, run.elapsed(WIFI, 1300))
        assertEquals(990L, run.total(1300))
        assertEquals(State.PENDING, run.stateOf(STABILIZATION))
        assertNull(run.elapsed(START_ACK, 1300))
    }

    @Test fun cancellingWhileAwaitingStartIgnoresLateAcknowledgementAndStopDelay() {
        val first = StreamStartup("A", false, 0)
        first.steps.forEachIndexed { index, step -> first.advance(step, index * 10L) }
        first.cancel(70)
        val next = StreamStartup("B", true, 100)
        first.acknowledgeStart(105)
        first.fail(120)
        assertEquals(State.CANCELLED, first.stateOf(START_ACK))
        assertEquals(20L, first.elapsed(START_ACK, 200))
        assertEquals(70L, first.total(200))
        assertEquals(State.CURRENT, next.stateOf(BLUETOOTH))
        assertEquals(State.PENDING, next.stateOf(START_ACK))
        assertEquals(100L, next.total(200))
    }
}
