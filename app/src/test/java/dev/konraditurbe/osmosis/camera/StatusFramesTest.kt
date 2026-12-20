package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.net.DumlTransport.Companion.hex
import org.junit.Assert.*
import org.junit.Test

class StatusFramesTest {
    private fun scan(datagram: ByteArray) = buildList {
        StatusFrames.forEachFrame(listOf(datagram)) { set, cmd, payload ->
            add(Triple(set, cmd, payload.toList()))
        }
    }

    @Test fun `scanner skips phantom headers and strips header and CRC in order`() {
        val first = reply(2, 0x80, hex("112233"))
        val bad = reply(0xb8, 0x87, hex("01"))
        bad[3] = (bad[3].toInt() xor 1).toByte()
        assertEquals(listOf(Triple(2, 0x80, hex("112233").toList()), Triple(2, 0xdc, hex("ff").toList())),
            scan(bad + first + reply(2, 0xdc, hex("ff"))))
        assertTrue(scan(first.copyOf(first.size - 1)).isEmpty())
    }
}
