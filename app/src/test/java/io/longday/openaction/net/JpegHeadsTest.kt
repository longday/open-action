package io.longday.openaction.net

import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.EmbeddedJpeg
import io.longday.openaction.core.ShootingDetails
import io.longday.openaction.core.thumbUrlPath
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JpegHeadsTest {
    private val file = CameraFile("frame.JPG", "", fileIndex = 0x640001)
    private val thumb = byteArrayOf(-1, -40, 42, -1, -39)
    private val expected = ShootingDetails(400, 1.0 / 250, -2.0 / 3, 2.8, 6.5)

    private fun jpeg(order: ByteOrder = ByteOrder.LITTLE_ENDIAN, ev: Int = -2): ByteArray {
        val tiff = ByteBuffer.allocate(124).order(order)
        fun entry(tag: Int, type: Int, value: Int) {
            tiff.putShort(tag.toShort()).putShort(type.toShort()).putInt(1)
            if (type == 3) tiff.putShort(value.toShort()).putShort(0) else tiff.putInt(value)
        }
        tiff.putShort(if (order == ByteOrder.LITTLE_ENDIAN) 0x4949 else 0x4d4d).putShort(42).putInt(8)
        tiff.putShort(1)
        entry(0x8769, 4, 26)
        tiff.putInt(0).putShort(5)
        entry(0x829a, 5, 92)
        entry(0x829d, 5, 100)
        entry(0x8827, 3, 400)
        entry(0x9204, 10, 108)
        entry(0x920a, 5, 116)
        tiff.putInt(0)
        tiff.putInt(1).putInt(250).putInt(28).putInt(10).putInt(ev).putInt(3).putInt(65).putInt(10)
        val body = "Exif\u0000\u0000".toByteArray() + tiff.array() + thumb
        return byteArrayOf(-1, -40, -1, -31, 0, (body.size + 2).toByte()) + body
    }

    @Test fun `one original range provides both thumbnail and typed details in either byte order`() {
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            var requests = 0
            val heads = JpegHeads { path, first, last ->
                requests++
                assertEquals("/v1?file_index=6553601&file_subtype=0&file_seg_subindex=0", path)
                assertEquals(0L, first)
                assertEquals(65535L, last)
                jpeg(order)
            }
            assertNull(heads.detailsFor(file))
            assertArrayEquals(thumb, heads.thumbnail(file.thumbUrlPath()))
            repeat(2) { assertEquals(expected, heads.detailsFor(file)) }
            assertEquals(1, requests)
        }
    }

    @Test fun `zero EV survives invalid unrelated denominators and missing thumbnail`() {
        val bytes = jpeg(ev = 0).copyOf(12 + 124)
        val heads = JpegHeads { _, _, _ -> bytes.apply { fill(0, 12 + 96, 12 + 100) } }
        assertNull(heads.thumbnail(file.thumbUrlPath()))
        assertEquals(expected.copy(shutterSeconds = null, exposureBiasEv = 0.0), heads.detailsFor(file))
        bytes.fill(0, 12 + 112, 12 + 116)
        heads.thumbnail(file.thumbUrlPath())
        assertNull(heads.detailsFor(file)?.exposureBiasEv)
        assertEquals(400, heads.detailsFor(file)?.iso)
    }

    @Test fun `truncated directories and out of bounds offsets cannot read into the next segment`() {
        val bytes = jpeg()
        for (size in 0 until 12 + 88) {
            assertNull(EmbeddedJpeg.fromHeader(bytes.copyOf(size)) { error("incomplete directory at $size") })
        }
        val heads = JpegHeads { _, _, _ -> bytes }
        bytes[5] = (8 + 116).toByte() // focal length is outside the declared APP1
        heads.thumbnail(file.thumbUrlPath())
        assertEquals(expected.copy(focalLengthMm = null), heads.detailsFor(file))
        bytes.fill(-1, 12 + 18, 12 + 22) // ExifIFD pointer
        bytes[5] = (bytes.size - 4).toByte()
        assertArrayEquals(thumb, heads.thumbnail(file.thumbUrlPath()))
        assertNull(heads.detailsFor(file))
    }

    @Test fun `details stay within one camera and storage and evict old frames`() {
        val bytes = jpeg()
        val heads = JpegHeads { _, _, _ -> bytes }
        heads.thumbnail(file.thumbUrlPath())
        assertNull(JpegHeads { _, _, _ -> error("unexpected request") }.detailsFor(file))
        assertNull(heads.detailsFor(file.copy(storage = 1, fileIndex = file.fileIndex or 0x40000000)))
        for (i in 1..96) heads.thumbnail(file.copy(fileIndex = file.fileIndex + i).thumbUrlPath())
        assertEquals("revisit after a grid of thumbnails", expected, heads.detailsFor(file))
        for (i in 97..4096) heads.thumbnail(file.copy(fileIndex = file.fileIndex + i).thumbUrlPath())
        assertNull(heads.detailsFor(file.copy(fileIndex = file.fileIndex + 1)))
        assertEquals(expected, heads.detailsFor(file))
    }

    @Test fun `ignored range does not drain the original and short responses are not padded`() {
        val input = ByteArray(EmbeddedJpeg.HEAD_BYTES + 8).inputStream()
        with(HttpClient()) {
            assertEquals(EmbeddedJpeg.HEAD_BYTES, input.readAtMost(EmbeddedJpeg.HEAD_BYTES).size)
            assertEquals(8, input.available())
            assertArrayEquals(thumb, thumb.inputStream().readAtMost(64))
        }
    }
}
