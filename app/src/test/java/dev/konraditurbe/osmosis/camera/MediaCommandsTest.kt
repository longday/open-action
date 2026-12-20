package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.net.DumlTransport.Companion.hex
import org.junit.Assert.*
import org.junit.Test

class MediaCommandsTest {
    @Test fun `highlight query and truncated unsorted reply`() {
        assertArrayEquals(hex("402f00010b000000400010400000"), MediaCommands.highlightCmd(0x40100040L))
        val payload = ByteArray(13) + hex("03000001010000ff04000000ff030000")
        assertEquals(listOf(4, 257), MediaCommands.parseHighlights(payload))
        payload[0] = 1
        assertTrue(MediaCommands.parseHighlights(payload).isEmpty())
    }

    @Test fun `status is unsigned and little endian`() {
        assertEquals(214, MediaCommands.replyStatus(hex("d6")))
        assertEquals(0xfed6, MediaCommands.replyStatus(hex("d6feab")))
    }
}
