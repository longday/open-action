package io.longday.openaction.net

import io.longday.openaction.ble.CameraModel
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.ShootingDetails
import io.longday.openaction.core.urlPath
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewShootingDetailsTest {
    private val action = CameraFile("clip.MP4", "", storage = 1)
    private val mavic = action.copy(fileIndex = 0x640001, segSubIndex = 2)
    private val heads = JpegHeads { _, _, _ -> error("unexpected JPEG request") }

    private fun ints(vararg values: Int) = ByteBuffer.allocate(4 * values.size).apply { values.forEach { putInt(it) } }.array()
    private fun box(type: String, body: ByteArray) = ints(body.size + 8) + type.toByteArray() + body
    private fun field(n: Int, data: ByteArray) = byteArrayOf((8 * n + 2).toByte(), data.size.toByte()) + data
    private fun iso(n: Int, value: Float) = field(n, ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
        .put(13).putFloat(value).array())
    private fun ratio(n: Int, vararg values: Byte) = field(n, field(1, values))
    private fun sample(name: String, fields: ByteArray) = field(1, field(1, field(1, "dvtm_$name.proto".toByteArray()))) +
        field(3, field(2, fields))

    private fun movie(frame: ByteArray, kind: String = "djmd", offset: Int = 20, wide: Boolean = false,
                      length: Int = frame.size, extra: ByteArray = byteArrayOf()): ByteArray {
        val description = box("stsd", ints(0, 1) + box(kind, ints(0, 1, 0)))
        val offsets = if (wide) box("co64", ints(0, 1, 0, offset)) else box("stco", ints(0, 1, offset))
        val table = description + box("stsc", ints(0, 1, 1, 1, 1)) + offsets + box("stsz", ints(0, 0, 1, length))
        val track = box("trak", box("mdia", box("minf", box("stbl", table))))
        return box("ftyp", "isom".toByteArray()) + box("mdat", frame + ByteArray(70000)) +
            box("moov", extra + track)
    }

    private inner class Source(val bytes: ByteArray, file: CameraFile = action, model: Int = 0x0018) {
        val item = file.copy(sizeBytes = bytes.size.toLong())
        var requests = 0
        var total = 0L
        val reader = PreviewShootingDetails(model, heads) { path, start, end ->
            assertEquals(item.urlPath(), path)
            assertTrue(start >= 0 && end < bytes.size && end - start in 0L..65535L)
            requests++
            total += end - start + 1
            bytes.copyOfRange(start.toInt(), end.toInt() + 1)
        }
        fun read() = reader.detailsFor(item)
    }

    @Test fun actionUsesFirstTimedSampleAndSkipsMediaAndLargeMovieBoxes() {
        val frame = sample("ac206", iso(3, 400f) + ratio(14, 65, 10) + ratio(15, 28, 10))
        val source = Source(movie(frame, extra = box("free", ByteArray(1024 * 1024))))
        assertEquals(ShootingDetails(400, null, null, 2.8, 6.5), source.read())
        assertTrue(source.total < 9000)
        val requests = source.requests
        source.read()
        assertEquals(requests, source.requests)
        assertNull(Source(movie(sample("ac206", iso(3, Float.NaN) + ratio(15, 28, 0)))).read())
    }

    @Test fun largeUnrelatedSampleTablesDoNotExhaustTheAction6RangeBudget() {
        val frame = sample("ac206", iso(3, 800f) + ratio(15, 23, 10))
        val prefix = box("ftyp", "isom".toByteArray()) + box("free", ByteArray(0)) + box("wide", ByteArray(0))
        fun track(kind: String): ByteArray {
            val table = box("stsd", ints(0, 1) + box(kind, ints(0, 1, 0))) +
                box("stsc", ints(0, 1, 1, 1, 1)) + box("stsz", ints(0, 0, 1956, frame.size) + ByteArray(7820)) +
                box("stco", ints(0, 1956, prefix.size + 8) + ByteArray(7820))
            return box("trak", box("mdia", box("minf", box("stbl", table))))
        }
        val tracks = track("hvc1") + track("mp4a") + track("djmd") + track("dbgi") + track("tmcd")
        val source = Source(prefix + box("mdat", frame) + box("moov", tracks + box("udta", ByteArray(80000))))
        assertEquals(ShootingDetails(800, null, null, 2.3, null), source.read())
        assertTrue(source.requests <= 16)
    }

    @Test fun aircraftUsesOnlyIndexedOriginalWithItsSegmentAndSchema() {
        val frame = sample("wm265e", iso(2, 800f) + ratio(3, 1, -6, 1)) // varint 250
        val source = Source(movie(frame, wide = true), mavic, CameraModel.ID_MAVIC_3)
        assertEquals(ShootingDetails(800, 1.0 / 250, null, null, null), source.read())
        val pro = sample("wm261", iso(9, 200f) + ratio(10, 1, 50) + ratio(11, 4, 1))
        assertEquals(ShootingDetails(200, 0.02, null, 4.0, null),
            Source(movie(pro), mavic, CameraModel.ID_MAVIC_3).read())
        assertNull(Source(movie(frame)).read())
        assertNull(Source(movie(sample("wm260", iso(9, 100f))), mavic, CameraModel.ID_MAVIC_3).read())
    }

    @Test fun unsupportedSourcesAndUncachedStillsDoNotProbe() {
        val file = mavic.copy(sizeBytes = 100000)
        for (id in listOf(null, 0x007e, 0x0006, 0x0018, CameraModel.ID_MAVIC_3)) {
            val reader = PreviewShootingDetails(id, heads) { _, _, _ -> error("unexpected request") }
            if (id != CameraModel.ID_MAVIC_3) assertNull(reader.detailsFor(file))
            assertNull(reader.detailsFor(file.copy(path = "still.JPG")))
            assertNull(reader.detailsFor(action))
            if (id != 0x0018) assertNull(reader.detailsFor(action.copy(sizeBytes = 100000)))
        }
    }

    @Test fun shortReadsMalformedSamplesAndInvalidTablesAreAbsent() {
        val frame = sample("ac206", iso(3, 100f))
        for (data in listOf(movie(frame, "hvc1"), movie(frame, offset = 8), movie(frame, length = 65537),
            movie(frame.copyOf(frame.size - 1)), movie(frame + ByteArray(12) { -128 }),
            movie(sample("ac206", iso(3, 100f) + iso(3, 200f))), movie(frame, offset = Int.MAX_VALUE),
            movie(frame, extra = ints(0, 0)))) {
            assertNull(Source(data).read())
        }
        val short = PreviewShootingDetails(0x0018, heads) { _, _, _ -> ByteArray(7) }
        assertNull(short.detailsFor(action.copy(sizeBytes = 100000)))
    }

    @Test fun adversarialBoxChainStopsAtRequestLimit() {
        val source = Source(ByteArray(32 * 8) { box("free", byteArrayOf())[it % 8] })
        assertNull(source.read())
        assertEquals(16, source.requests)
        assertEquals(128L, source.total)
    }
}
