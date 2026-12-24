package io.longday.openaction.camera

import io.longday.openaction.net.DumlTransport.Companion.hex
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

    @Test fun `Action 6 playback ignores trailing data after the two declared highlights`() {
        // Reproduce the observed offsets and times, not a full capture. The tail is opaque.
        val reply = ByteArray(42)
        reply[13] = 2
        hex("aa010000").copyInto(reply, 16)
        hex("b9130000").copyInto(reply, 21)
        hex("60000000").copyInto(reply, 28)
        assertEquals(listOf(426, 5049), MediaCommands.parseHighlights(reply))
    }

    @Test fun `status is unsigned and little endian`() {
        assertEquals(214, MediaCommands.replyStatus(hex("d6")))
        assertEquals(0xfed6, MediaCommands.replyStatus(hex("d6feab")))
    }
}
