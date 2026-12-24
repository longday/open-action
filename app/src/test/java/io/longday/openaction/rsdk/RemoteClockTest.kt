package io.longday.openaction.rsdk

import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.duml.OsmoCommands
import org.junit.Assert.*
import org.junit.Test

class RemoteClockTest {
    private val timers = sortedMapOf<Long, () -> Unit>()
    private val writes = mutableListOf<DjiMessage>()
    private val results = mutableListOf<Int?>()
    private var reject = -1
    private val clock = RemoteClock(
        later = { delay, action -> timers[delay] = action },
        write = { writes.add(DjiMessage.fromBytes(it)); writes.size != reject },
        ready = { results.add(it) },
    )
    private fun start() {
        clock.start()
        timers.getValue(140).invoke()
    }
    private fun pair(status: Byte = 1) = clock.receive(
        DjiMessage(0x0207, OsmoCommands.PAIR_MSG_ID, 0x4507c0, byteArrayOf(0, status)),
    )
    private fun ack(id: Int) = clock.receive(DjiMessage(0x0228, id, 0x6a00c0, byteArrayOf(0, 1, 0)))

    @Test fun onlyMatchingClockReplyStartsControlOnce() {
        start()
        pair()
        pair()
        timers.getValue(150).invoke()
        val set = writes.single { it.type == 0x6a0040 }
        assertEquals(0x2802, set.target)
        ack(set.id + 1)
        assertTrue(results.isEmpty())
        ack(set.id)
        timers.getValue(1200).invoke()
        assertEquals(listOf(0), results)
    }

    @Test fun approvalRequiredSkipsWriteEvenOnLateApproval() {
        start()
        pair(2)
        pair()
        assertEquals(listOf(null), results)
        assertFalse(writes.any { it.type == 0x6a0040 })
    }

    @Test fun timeoutDoesNotLetALatePairingChangeTheClock() {
        start()
        timers.getValue(1200).invoke()
        pair()
        assertEquals(listOf(null), results)
        assertFalse(writes.any { it.type == 0x6a0040 })
    }

    @Test fun disconnectCancelsPairingAndTimeout() {
        clock.start()
        clock.cancel()
        timers.values.forEach { it() }
        assertEquals(1, writes.size)
        assertTrue(results.isEmpty())
    }

    @Test fun latePairCannotWriteAfterControlHasStarted() {
        start()
        pair()
        timers.getValue(1200).invoke()
        timers.getValue(150).invoke()
        assertEquals(listOf(null), results)
        assertFalse(writes.any { it.type == 0x6a0040 })
    }

    @Test fun rejectedClockWriteDoesNotBlockControl() {
        reject = 3
        start()
        pair()
        timers.getValue(150).invoke()
        assertEquals(listOf(null), results)
    }
}
