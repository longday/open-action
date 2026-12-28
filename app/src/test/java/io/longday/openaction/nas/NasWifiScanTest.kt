package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.stream.DumlReassembler
import org.junit.Assert.*
import org.junit.Test

class NasWifiScanTest {
    private val scan = NasWifiScan(12)
    private val frames = DumlReassembler()
    private fun NasWifiScan.feed(bytes: ByteArray) = frames.feed(bytes).firstNotNullOfOrNull(::accept)
    private fun ack(id: Int = 12, code: Byte = 0) = DjiMessage(0x0207, id, 0xAB07C0, byteArrayOf(code)).encode()
    private fun push(records: ByteArray, flag: Byte = 0) =
        DjiMessage(0x0207, 7, 0xAC0740, byteArrayOf(0, 0x11, flag, 0) + records).encode()
    private val record = byteArrayOf(9, 2, 1, 72, 1, 0, -1, 0, 42)

    @Test fun `station and AP are opposite single-byte commands`() {
        for ((mode, value) in listOf(NasQuery.Mode.STATION to 1, NasQuery.Mode.AP to 0)) {
            val frame = DjiMessage.fromBytes(NasWifiScan.switchMode(mode, 42))
            assertEquals(0x0702, frame.target)
            assertEquals(0x480740, frame.type)
            assertEquals(42, frame.id)
            assertArrayEquals(byteArrayOf(value.toByte()), frame.payload)
        }
    }

    @Test fun `Action 6 snapshot has 32 records despite zero count and spans three notifications`() {
        val records = ByteArray(633)
        repeat(31) { records[it * 20] = 20 }
        records[620] = 13
        record.copyInto(records, 621, 1)
        val frame = push(records)
        assertEquals(650, frame.size)
        assertEquals(6, frame[2].toInt())
        assertNull(scan.feed(ack()))
        assertNull(scan.feed(frame.copyOfRange(0, 244)))
        assertNull(scan.feed(frame.copyOfRange(244, 488)))
        val result = scan.feed(frame.copyOfRange(488, 650)) as NasWifiScan.Snapshot
        assertEquals(32, result.networks.size)
        val last = result.networks.last()
        assertTrue(last.supported)
        assertEquals(72, last.signal)
        assertArrayEquals(byteArrayOf(-1, 0, 42, 0, 0, 0, 0), last.ssid)
        assertNull(scan.timeout())
        assertNull(scan.feed(frame))
    }

    @Test fun `timeout ends an accepted scan and a late push cannot complete a retry`() {
        assertNull(scan.feed(ack()))
        assertEquals(NasWifiScan.Timeout, scan.timeout())
        assertNull(scan.feed(push(record)))
        val retry = NasWifiScan(13)
        assertNull(retry.feed(ack() + push(record)))
        assertEquals(224, (retry.feed(ack(13, -32)) as NasWifiScan.Rejected).code)
        assertNull(retry.feed(ack(13) + push(record)))
    }

    @Test fun `phone network leads and the camera order is otherwise kept`() {
        val networks = listOf("a", "b", "home", "c").map { NasWifiScan.Network(it.toByteArray(), 2, true, 70, 1) }
        fun names(phone: String?) = networks.phoneFirst(phone).map { it.ssid.decodeToString() }
        assertEquals(listOf("home", "a", "b", "c"), names("home"))
        assertEquals(listOf("a", "b", "home", "c"), names("Home"))
        assertEquals(listOf("a", "b", "home", "c"), names(null))
    }

    @Test fun `no partial results from corrupt snapshots or deltas`() {
        val bad = push(record).also { it[14] = 1 }
        assertNull(scan.feed(ack() + bad + push(record, 2)))
        for (size in listOf(0, 6, 9, 39)) assertNull(scan.feed(push(record + byteArrayOf(size.toByte()))))
        val result = scan.feed(push(record)) as NasWifiScan.Snapshot
        assertArrayEquals(byteArrayOf(-1, 0, 42), result.networks.single().ssid)
    }
}
