package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import org.junit.Assert.*
import org.junit.Test

class NasWifiJoinTest {
    private fun network(ssid: ByteArray = byteArrayOf(-1, 0, 65), supported: Boolean = true) =
        NasWifiScan.Network(ssid, 2, supported, 70, 1)
    private val selected = network()
    private val unsupported = network(supported = false)
    private val hidden = network(byteArrayOf())
    private val join = NasWifiJoin(NasWifiScan.Snapshot(listOf(selected, unsupported, hidden)), 42)
    private fun response(vararg data: Byte, id: Int = 42) = DjiMessage(0x0207, id, 0x4707C0, data)

    @Test fun `only the chosen scan entry is sent and raw SSID bytes round trip`() {
        for (candidate in listOf(network(), hidden, unsupported)) {
            assertThrows(IllegalArgumentException::class.java) { join.request(candidate, byteArrayOf()) }
        }
        assertThrows(IllegalArgumentException::class.java) { join.request(selected, ByteArray(256)) }
        val request = DjiMessage.fromBytes(join.request(selected, byteArrayOf(70, 71)))
        assertEquals(0x0702, request.target)
        assertEquals(0x470740, request.type)
        assertEquals(42, request.id)
        assertArrayEquals(byteArrayOf(3, -1, 0, 65, 2, 70, 71), request.payload)
        assertThrows(IllegalStateException::class.java) { join.request(selected, byteArrayOf()) }
    }

    @Test fun `only matching explicit success accepts the join`() {
        assertNull(join.reply(response(0, 0)))
        join.request(selected, byteArrayOf())
        assertNull(join.reply(response(0, 0, id = 43)))
        assertEquals(NasWifiJoin.Accepted, join.reply(response(0, 0)))
        assertNull(join.timeout())
    }

    @Test fun `unexpected matching replies preserve status without becoming timeouts`() {
        for ((frame, expected) in listOf(
            response() to NasWifiJoin.Unexpected(null, null, 0),
            response(0) to NasWifiJoin.Unexpected(0, null, 1),
            response(0, -1) to NasWifiJoin.Unexpected(0, 255, 2),
            response(0, 0, 1) to NasWifiJoin.Unexpected(0, 0, 3),
        )) {
            val attempt = NasWifiJoin(NasWifiScan.Snapshot(listOf(selected)), 42)
            attempt.request(selected, byteArrayOf())
            assertEquals(expected, attempt.reply(frame))
            assertNull(attempt.timeout())
            assertNull(attempt.reply(response(0, 0)))
        }
    }

    @Test fun `timeout does not become a password rejection or a late success`() {
        join.request(selected, byteArrayOf())
        assertEquals(NasWifiJoin.Timeout, join.timeout())
        assertNull(join.reply(response(0, 0)))
        assertNull(join.reply(response(-32)))
    }

    @Test fun `refusal is terminal without retrying the saved network`() {
        join.request(selected, byteArrayOf())
        assertEquals(224, (join.reply(response(-32)) as NasWifiJoin.Rejected).code)
        assertNull(join.timeout())
        assertThrows(IllegalStateException::class.java) { join.request(selected, byteArrayOf()) }
    }
}
