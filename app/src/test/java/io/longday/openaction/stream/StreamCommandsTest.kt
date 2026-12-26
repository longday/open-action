package io.longday.openaction.stream

import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.duml.OsmoCommands
import io.longday.openaction.stream.StreamCommands.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamCommandsTest {
    private val events = mutableListOf<String>()
    private var timer: Runnable? = null
    private var accepted = true
    private var resumed = false
    private val commands = StreamCommands(
        schedule = { task, _ -> check(timer == null); timer = task },
        cancelTimer = { if (timer === it) timer = null },
        send = { stop -> events += if (stop) "stop" else "start"; accepted },
        started = { events += "active" },
        finished = { events += it.name; resumed = it.canResume },
    )

    private fun timeout() = checkNotNull(timer).also { timer = null }.run()
    private val startId = DjiMessage.fromBytes(OsmoCommands.startStream()).id
    private val stopId = DjiMessage.fromBytes(OsmoCommands.stopStream()).id
    private fun ack() = commands.reply(stopId, byteArrayOf(0))
    private fun started() = commands.reply(startId, byteArrayOf(0))

    @Test fun acknowledgedStopDoesNotImmediatelyReleaseTheLink() {
        commands.start(); started(); commands.stop(); commands.stop()
        assertEquals(listOf("start", "active", "stop"), events)
        commands.reply(stopId, byteArrayOf(1)); timeout()
        ack(); ack()
        assertEquals(listOf("start", "active", "stop", "stop"), events)
        timeout()
        assertEquals(Result.STOP_ACKNOWLEDGED.name, events.last())
        assertNull(timer)
    }

    @Test fun acknowledgedStopAllowsPendingGpsOnlyAfterObservation() {
        commands.start(); started(); commands.stop(); ack()
        assertEquals(false, resumed)
        timeout()
        assertEquals(true, resumed)
    }

    @Test fun standaloneStopCanBeCancelledUntilAWriteIsAccepted() {
        accepted = false
        commands.stopExisting(); commands.stop()
        accepted = true
        commands.stopExisting(); ack()
        assertEquals(listOf("stop", Result.CANCELLED.name), events)
        assertNull(timer)
    }

    @Test fun lateWarningRetriesStopOnceAndRequiresAnotherAcknowledgement() {
        commands.start(); started(); commands.stop(); ack()
        repeat(5) { commands.receiverWarning() }
        ack()
        assertEquals(listOf("start", "active", "stop"), events)
        timeout()
        assertEquals(listOf("start", "active", "stop", "stop"), events)
        ack(); timeout()
        assertEquals(Result.STOP_ACKNOWLEDGED.name, events.last())
    }

    @Test fun warningAfterSecondAcknowledgementCannotLoopOrReportSuccess() {
        commands.start(); started(); commands.stop(); ack()
        commands.receiverWarning(); timeout(); ack(); commands.receiverWarning()
        assertEquals(listOf("start", "active", "stop", "stop", Result.STOP_UNCONFIRMED.name), events)
        assertNull(timer)
    }

    @Test fun replyAfterLastRetransmissionStillEntersObservation() {
        commands.start(); started(); commands.stop(); ack()
        commands.receiverWarning(); timeout(); timeout(); timeout()
        ack(); timeout()
        assertEquals(listOf("start", "active", "stop", "stop", "stop", "stop", Result.STOP_ACKNOWLEDGED.name), events)
    }

    @Test fun disconnectDuringObservationCancelsDeadlineAndFurtherWrites() {
        commands.start(); started(); commands.stop(); ack(); commands.close()
        commands.receiverWarning(); ack()
        assertEquals(listOf("start", "active", "stop"), events)
        assertNull(timer)
    }

    @Test fun silenceOrRejectedWritesCannotConfirmStop() {
        commands.start(); started(); commands.stop()
        commands.reply(stopId, byteArrayOf()); timeout()
        commands.reply(stopId, byteArrayOf(0, 1)); timeout(); timeout(); ack()
        assertEquals(listOf("start", "active", "stop", "stop", "stop", Result.STOP_UNCONFIRMED.name), events)
        assertEquals(false, resumed)
        assertNull(timer)
    }

    @Test fun neverQueuedStopCannotUseAnUnrelatedReply() {
        commands.start(); started(); accepted = false; commands.stop(); ack()
        repeat(3) { timeout() }
        assertEquals(Result.STOP_UNCONFIRMED.name, events.last())
    }

    @Test fun cancelImmediatelySendsStopAndIgnoresALateStartOrSetupReply() {
        commands.start(); commands.stop()
        assertEquals(listOf("start", "stop"), events)
        started()
        commands.reply(DjiMessage.fromBytes(OsmoCommands.prepareLiveStreamStage2()).id, byteArrayOf(0))
        assertEquals(listOf("start", "stop"), events)
        ack(); timeout()
        assertEquals(Result.STOP_ACKNOWLEDGED.name, events.last())
    }

    @Test fun unansweredStartStillRequiresStop() {
        commands.start(); timeout(); timeout()
        assertEquals(listOf("start", "start", "stop"), events)
        ack(); timeout()
        assertEquals(Result.START_FAILED.name, events.last())
    }

    @Test fun stopReplyCannotConfirmStartAndStartReplyCannotConfirmStop() {
        commands.start(); ack()
        assertEquals(listOf("start"), events)
        started(); commands.stop(); started()
        repeat(3) { timeout() }
        assertEquals(Result.STOP_UNCONFIRMED.name, events.last())
    }

    @Test fun startRejectionDoesNotReportActive() {
        commands.start(); commands.reply(startId, byteArrayOf(1)); ack(); timeout()
        assertEquals(listOf("start", "stop", Result.START_FAILED.name), events)
    }

    @Test fun closedSessionIgnoresALateStartAndStopReply() {
        commands.start(); started(); commands.stop(); commands.close(); ack(); commands.start()
        assertEquals(listOf("start", "active", "stop"), events)
        assertNull(timer)
    }

    @Test fun standaloneStopNeverStartsOrAcceptsAnOldStartReply() {
        commands.stopExisting(); commands.stop(); commands.start(); started()
        assertEquals(listOf("stop"), events)
        ack(); timeout()
        assertEquals(listOf("stop", Result.STOP_ACKNOWLEDGED.name), events)
        assertNull(timer)
    }

    @Test fun cancellingBeforeSetupCompletesNeverSendsStart() {
        commands.stop(); commands.start()
        assertEquals(listOf(Result.CANCELLED.name), events)
        assertNull(timer)
    }
}
