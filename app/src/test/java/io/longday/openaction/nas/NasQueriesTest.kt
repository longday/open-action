package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.nas.NasQuery.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NasQueriesTest {
    private val id = 0x8039

    @Test fun `mode and scan address different receivers and ACK does not supply a list`() {
        val mode = DjiMessage.fromBytes(WIFI_MODE.request(id))
        assertEquals(0x0702, mode.target)
        assertEquals(0x390740, mode.type)
        assertEquals(listOf<Byte>(0), mode.payload.toList())
        val scan = DjiMessage.fromBytes(WIFI_SCAN.request(id))
        assertEquals(0x1B02, scan.target)
        assertEquals(0xAB0740, scan.type)
        assertEquals(0, scan.payload.size)
        val ack = DjiMessage(0x0207, id, 0xAB07C0, byteArrayOf(0))
        assertEquals(ScanAccepted, WIFI_SCAN.reply(ack, id))
        assertNull(WIFI_MODE.reply(ack, id))
        assertNull(WIFI_SCAN.reply(ack, id + 1))
        assertNull(WIFI_SCAN.reply(scan, id))
    }

    @Test fun `missing or unknown mode does not imply AP and errors stay unsigned`() {
        fun mode(vararg bytes: Byte) = WIFI_MODE.reply(DjiMessage(0x0207, id, 0x3907C0, bytes), id)
        assertEquals(Mode.AP, mode(0, 0))
        assertEquals(Mode.STATION, mode(0, 1))
        assertEquals(Rejected(224), mode(-32))
        assertNull(mode())
        assertNull(mode(0))
        assertNull(mode(0, 2))
    }

    @Test fun `status separates the top bit from the version and rejects a short success`() {
        val request = DjiMessage.fromBytes(TRANSFER_STATUS.request(id))
        assertEquals(0xF002, request.target)
        assertEquals(0x2B0040, request.type)
        assertEquals(listOf<Byte>(1, 1), request.payload.toList())
        fun status(vararg bytes: Byte) = TRANSFER_STATUS.reply(DjiMessage(0x02F0, id, 0x2B00C0, bytes), id)
        assertEquals(Status(0x01010926, false), status(0, 0x26, 9, 1, 1))
        assertEquals(Status(0x01010926, true), status(0, 0x26, 9, 1, -127))
        assertEquals(Rejected(1), status(1, 0, 0, 0, 0))
        assertNull(status(0, 0x26, 9, 1))
    }
}
