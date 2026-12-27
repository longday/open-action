package io.longday.openaction.stream

import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.duml.OsmoCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The camera's BLE notifications are not one-frame-each: a frame can be split across two, or two
 * can share one. Reading payloads out of a frame the reassembler had to stitch is the only way
 * to tell this works without hardware.
 */
class DumlReassemblerTest {

    private val frame = OsmoCommands.startStream()

    @Test
    fun `one complete frame passes through untouched`() {
        val out = DumlReassembler().feed(frame)
        assertEquals(1, out.size)
        assertEquals(frame.toList(), (out[0].encode()).toList())
    }

    @Test
    fun `a frame split across two notifications is stitched back together`() {
        val r = DumlReassembler()
        val cut = frame.size / 2
        assertTrue(r.feed(frame.copyOfRange(0, cut)).isEmpty())
        val out = r.feed(frame.copyOfRange(cut, frame.size))
        assertEquals(1, out.size)
        assertEquals(frame.toList(), out[0].encode().toList())
    }

    @Test
    fun `two frames in one notification both come out`() {
        val r = DumlReassembler()
        val out = r.feed(OsmoCommands.prepareLiveStreamStage1() + OsmoCommands.stopStream())
        assertEquals(2, out.size)
        assertEquals(0xE1, out[0].cmdId)
        assertEquals(listOf(0x01, 0x01, 0x1A, 0x00, 0x01, 0x02), out[1].payload.map { it.toInt() and 0xFF })
    }

    @Test fun `only the receiver interruption push warns during a stream`() {
        val body = byteArrayOf(1, 1, 0x49, 0, 14, 1, 11, 0, 1, 0, 0, 0, 1, 5, 0, 1, 3, 4, 2)
        fun packet(data: ByteArray, type: Int = 0x8E0240) = DjiMessage(0x0208, 1, type, data).encode()
        val reader = DumlReassembler()
        val warning = packet(body)
        assertTrue(reader.feed(warning.copyOfRange(0, 8)).isEmpty())
        val frames = reader.feed(warning.copyOfRange(8, warning.size) +
            packet(body, 0x8E02C0) + packet(body.copyOf(18)) +
            packet(body.copyOf().apply { this[2] = 0x1A }) +
            packet(body.copyOf().apply { this[18] = 1 }) + OsmoCommands.stopStream())
        assertEquals(listOf(true, false, false, false, false, false), frames.map { it.receiverWarning() })
    }

    @Test fun `ten bit length survives a split header and more than 512 buffered bytes`() {
        val reader = DumlReassembler()
        val body = ByteArray(1010) { it.toByte() }
        val long = DjiMessage(0x0207, 1, 0xAC0740, body).encode()
        assertEquals(0x07, long[2].toInt())
        assertTrue(reader.feed(long.copyOfRange(0, 2)).isEmpty())
        assertTrue(reader.feed(long.copyOfRange(2, 732)).isEmpty())
        val frames = reader.feed(long.copyOfRange(732, long.size) + frame)
        assertEquals(2, frames.size)
        org.junit.Assert.assertArrayEquals(body, frames.first().payload)
        org.junit.Assert.assertArrayEquals(frame, frames.last().encode())
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            DjiMessage(0x0207, 1, 0xAC0740, ByteArray(1011)).encode()
        }
    }

    @Test fun `invalid long header cannot hide a valid frame`() {
        val noise = byteArrayOf(0x55, -1, 7, 0, 0x55, 1, 4, 0)
        val result = DumlReassembler().feed(noise + frame)
        org.junit.Assert.assertArrayEquals(frame, result.single().encode())
    }

    @Test
    fun `leading garbage is skipped up to the next start-of-frame byte`() {
        val out = DumlReassembler().feed(byteArrayOf(0x00, 0x11, 0x22) + frame)
        assertEquals(1, out.size)
        assertEquals(frame.toList(), out[0].encode().toList())
    }

    @Test
    fun `noise alone yields nothing and does not grow without bound`() {
        val r = DumlReassembler()
        repeat(10) { assertTrue(r.feed(ByteArray(100) { 0x11.toByte() }).isEmpty()) }
        assertTrue(r.feed(frame).isNotEmpty())
    }
}
