package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.net.DumlTransport.Companion.hex
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class InlineCommandQueueTest {
    private val host = ScriptedHost()
    private val steps = mutableListOf<Triple<Int, Int, Int>>()
    private val queue = InlineCommandQueue(host) { transfer, tick, _, from ->
        steps.add(Triple(transfer.ctr, tick, from))
        transfer.next(tick, if (tick < 2) Answer.SILENT else Answer.DONE, 0) == ListTransfer.Action.RELEASE
    }

    // The request thread only sleeps after enqueueing. Wait for that boundary, not a fixed delay.
    private fun request(block: () -> ByteArray?): FutureTask<ByteArray?> {
        val result = FutureTask(block)
        val thread = Thread(result).apply { start() }
        val until = System.nanoTime() + 1_000_000_000L
        while (thread.state != Thread.State.TIMED_WAITING && !result.isDone && System.nanoTime() < until) Thread.yield()
        assertFalse(result.isDone)
        return result
    }

    @Test fun `dispatch waits for matching reply before sending next command`() {
        val one = request { queue.runCommand(2, 12, hex("01010001"), 8, 2, cmdType = 4) }
        queue.dispatchNext()
        val two = request { queue.runCommand(2, 0xbf, hex("ff"), 1, 0) }
        queue.service(listOf(reply(2, 0xbf, hex("03"))))
        queue.dispatchNext()
        assertEquals(listOf(Send(2, 12, "01010001", 8, 2, 4)), host.sends)
        assertFalse(one.isDone)
        queue.service(listOf(reply(2, 12, hex("42"))))
        assertArrayEquals(hex("42"), one.get(1, TimeUnit.SECONDS))
        queue.dispatchNext()
        assertEquals(Send(2, 0xbf, "ff"), host.sends.last())
        queue.service(listOf(reply(2, 0xbf, hex("00"))))
        assertArrayEquals(hex("00"), two.get(1, TimeUnit.SECONDS))
    }

    @Test fun `deadline returns null and inactive queue does not enqueue`() {
        val command = request { queue.runCommand(2, 12, hex("01"), 1, 0, timeoutMs = -1) }
        queue.dispatchNext()
        queue.service(emptyList())
        assertNull(command.get(400, TimeUnit.MILLISECONDS))
        host.keepAliveOn = false
        assertNull(queue.runCommand(2, 12, hex("02"), 1, 0))
        queue.dispatchNext()
        assertEquals(listOf(Send(2, 12, "01")), host.sends)
    }

    @Test fun `stream sends one prime per tick then returns all datagrams`() {
        val frames = listFrames("nano_45.bin")
        val query = request { queue.runManifestQuery(hex("01"), hex("02"), hex("03")) }
        queue.dispatchNext()
        queue.service(frames.take(1))
        assertEquals(listOf("01", "02"), host.sends.map { it.hex })
        queue.service(frames.drop(1))
        assertEquals(listOf("01", "02", "03"), host.sends.map { it.hex })
        assertFalse(query.isDone)
        queue.service(emptyList())
        assertArrayEquals(frames.fold(byteArrayOf(), ByteArray::plus), query.get(1, TimeUnit.SECONDS))
    }

    @Test fun `SD release gates primes and internal ticks start at the last prime`() {
        val query = request { queue.runManifestQuery(hex("01"), hex("02"), hex("03"),
            sdTransfer = ListTransfer.byTick(1), internalTransfer = ListTransfer.byTick(2)) }
        queue.dispatchNext()
        repeat(2) { queue.service(listOf(hex("abcd"))) }
        assertEquals(listOf("01"), host.sends.map { it.hex })
        queue.service(listOf(hex("ef")))
        assertEquals(listOf("01", "02"), host.sends.map { it.hex })
        queue.service(listOf(hex("0123")))
        assertEquals(listOf("01", "02", "03"), host.sends.map { it.hex })
        repeat(2) { queue.service(listOf(hex("45"))) }
        assertEquals(listOf(Triple(1, 1, 0), Triple(1, 2, 0), Triple(2, 1, 7), Triple(2, 2, 7)), steps)
        assertArrayEquals(hex("abcdabcdef01234545"), query.get(1, TimeUnit.SECONDS))
    }

    @Test fun `stream deadline returns partial data`() {
        val query = request { queue.runManifestQuery(hex("01"), timeoutMs = -1) }
        queue.dispatchNext()
        queue.service(listOf(hex("ab"), hex("cd")))
        assertArrayEquals(hex("abcd"), query.get(1, TimeUnit.SECONDS))
        assertTrue(host.lines.any { "manifest stream deadline after 1 ticks" in it })
    }
}
