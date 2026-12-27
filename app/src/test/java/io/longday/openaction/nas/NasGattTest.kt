package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test

class NasGattTest {
    private class PairRadio(private val respondAt: Int, private val status: Byte) : NasRadio {
        override val disconnected = false
        private val reply = CompletableDeferred<DjiMessage>()
        val writes = mutableListOf<ByteArray>()

        fun send(frame: ByteArray) {
            writes += frame.copyOf()
            val request = DjiMessage.fromBytes(frame)
            if (writes.size == respondAt) reply.complete(
                DjiMessage(0x0207, request.id, 0x4507c0, byteArrayOf(0, status)),
            )
        }

        override suspend fun <T : Any> exchange(frame: ByteArray, decode: (DjiMessage) -> T?): T {
            send(frame)
            return checkNotNull(decode(reply.await()))
        }

        override fun close() = reply.cancel()
    }

    @Test fun `silent loss retries the identical pairing frame only until a reply`() {
        for (attempt in 1..3) {
            val radio = PairRadio(attempt, 1)
            assertEquals(1, NasClock().run { radio.awaitPairStatus(radio::send) })
            assertEquals(attempt, radio.writes.size)
            radio.writes.forEach { assertArrayEquals(radio.writes.first(), it) }
        }
    }

    @Test fun `approval required is a reply and must not be retried`() {
        val radio = PairRadio(1, 2)
        assertEquals(2, NasClock().run { radio.awaitPairStatus(radio::send) })
        assertEquals(1, radio.writes.size)
    }

    @Test fun `one busy heartbeat does not discard a transfer and recovery clears misses`() {
        val health = NasHeartbeat()
        assertTrue(health.alive(false))
        assertTrue(health.alive(false))
        assertTrue(health.alive(true))
        assertTrue(health.alive(false))
        assertTrue(health.alive(false))
        assertFalse(health.alive(false))
    }
}
