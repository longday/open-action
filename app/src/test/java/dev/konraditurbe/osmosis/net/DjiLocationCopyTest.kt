package dev.konraditurbe.osmosis.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

class DjiLocationCopyTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun keepsFirstPointAndAllOriginalPayloads() {
        val input = movie(sample(), sample(lat = 11.0, time = "00:00:01"))
        val out = temp.newFile()
        assertTrue(export(input, out))
        val result = out.readBytes()
        val text = result.toString(Charsets.ISO_8859_1)
        val xyz = text.indexOf("©xyz") - 4
        val moov = text.indexOf("moov") - 4
        val udta = text.indexOf("udta") - 4
        val bytes = ByteBuffer.wrap(result)
        assertEquals(result.size - moov, bytes.getInt(moov))
        assertEquals(udta + bytes.getInt(udta), xyz + bytes.getInt(xyz))
        assertEquals("+10.0000000-005.0000000/", text.substring(xyz + 12, xyz + bytes.getInt(xyz)))
        val added = bytes.getInt(xyz)
        bytes.putInt(moov, bytes.getInt(moov) - added)
        bytes.putInt(udta, bytes.getInt(udta) - added)
        assertArrayEquals(input, result.copyOf(xyz) + result.copyOfRange(xyz + added, result.size))
    }

    @Test fun rejectsUnknownUnitsOutOfRangeAndMissingCoordinates() {
        for (bad in listOf(
            sample(units = 2), sample(lat = -90.01), sample(lon = 180.01), sample(lat = Double.NaN),
            sample(lon = Double.POSITIVE_INFINITY), sample(lat = 0.0, lon = 0.0), sample(missingLon = true),
            sample(time = null), sample(time = "00:61:01"),
        )) {
            val gps = DjiTimedGps(EPOCH)
            assertNull(gps.accept(ByteBuffer.wrap(bad), 0))
            assertNull(gps.accept(ByteBuffer.wrap(sample(time = "00:00:01")), 1000))
        }
    }

    @Test fun requiresFreshAdvancingClockAtSampleTime() {
        for ((first, next, elapsed) in listOf(
            Triple("00:00:00", "00:00:00", 1000L), // frozen
            Triple("00:00:00", "00:00:01", 10_000L), // too slow
            Triple("00:00:01", "00:00:00", 1000L), // backwards
            Triple("00:00:03", "00:00:04", 1000L), // future
        )) {
            val gps = DjiTimedGps(EPOCH)
            assertNull(gps.accept(ByteBuffer.wrap(sample(time = first)), 0))
            assertNull(gps.accept(ByteBuffer.wrap(sample(time = next)), elapsed))
        }
        val gps = DjiTimedGps(EPOCH)
        assertNull(gps.accept(ByteBuffer.wrap(sample()), 30_001))
        assertNull(gps.accept(ByteBuffer.wrap(sample(time = "00:00:01")), 31_001))
    }

    @Test fun handlesRadiansAndClockQuantizationAfterMissingFix() {
        val gps = DjiTimedGps(EPOCH)
        assertNull(gps.accept(ByteBuffer.wrap(sample(time = null)), 0))
        assertNull(gps.accept(ByteBuffer.wrap(sample(lat = Math.PI / 4, lon = 0.0, units = 0, time = "00:00:02")), 500))
        assertEquals("+45.0000000+000.0000000/", gps.accept(ByteBuffer.wrap(sample(time = "00:00:03")), 1100))
    }

    @Test fun fastStartWithoutTelemetryReportsNoLocationInsteadOfAnIoFailure() {
        val out = temp.newFile()
        val bytes = ByteBuffer.allocate(32).putInt(12).put("ftypisom".toByteArray())
            .putInt(8).put("moov".toByteArray()).putInt(12).put("mdatdata".toByteArray()).array()
        assertFalse(export(bytes, out))
        assertEquals(0L, out.length())
    }
    @Test fun noVerifiedPointDoesNotStartCopy() {
        val out = temp.newFile()
        assertFalse(export(movie(sample(), sample()), out))
        assertEquals(0, out.length())
    }

    @Test fun malformedBoxOffsetAndProtobufCannotEscapeTheirBounds() {
        val good = movie(sample(), sample(time = "00:00:01"))
        val badOffset = good.copyOf()
        ByteBuffer.wrap(badOffset).putInt(good.toString(Charsets.ISO_8859_1).indexOf("stco") + 12, 0)
        for (data in listOf(good.copyOf(good.size - 1), badOffset, movie(byteArrayOf(10, 100), sample()),
            movie(ByteArray(11) { 0x80.toByte() }, sample()), movie(sample(schema = "dvtm_ac204.proto"), sample()))) {
            val out = temp.newFile()
            assertThrows(IOException::class.java) { export(data, out) }
            assertEquals(0, out.length())
        }
    }

    @Test fun cancellationPropagatesToCaller() {
        val out = temp.newFile()
        assertThrows(CancellationException::class.java) {
            export(movie(sample(), sample(time = "00:00:01")), out) { throw CancellationException() }
        }
        assertEquals(0, out.length())
    }

    private fun export(data: ByteArray, target: File, checkpoint: () -> Unit = {}): Boolean {
        val source = temp.newFile().apply { writeBytes(data) }
        return source.inputStream().use { input ->
            target.outputStream().use { output -> DjiLocationCopy.write(input.channel, output.channel, checkpoint) }
        }
    }

    private fun sample(
        lat: Double = 10.0, lon: Double = -5.0, units: Int = 1, missingLon: Boolean = false,
        time: String? = "00:00:00", schema: String = "dvtm_ac206.proto",
    ): ByteArray {
        fun field(n: Int, bytes: ByteArray) = byteArrayOf((8 * n + 2).toByte(), bytes.size.toByte()) + bytes
        fun double(n: Int, v: Double) = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
            .put((8 * n + 1).toByte()).putDouble(v).array()
        val coords = byteArrayOf(8, units.toByte()) + double(2, lat) + if (missingLon) byteArrayOf() else double(3, lon)
        val clock = if (time == null) byteArrayOf() else field(6, field(1, "2020-01-01 $time".toByteArray()))
        return field(1, field(1, field(1, schema.toByteArray()))) + field(3, field(4, field(2, field(1, coords) + clock)))
    }

    private fun movie(first: ByteArray, second: ByteArray): ByteArray {
        fun ints(vararg values: Int) = ByteBuffer.allocate(values.size * 4).apply { values.forEach { putInt(it) } }.array()
        fun box(type: String, body: ByteArray) = ints(body.size + 8) + type.toByteArray() + body
        val header = box("ftyp", "isom".toByteArray())
        val offset = header.size + 8
        val samples = box("stsd", ints(0, 1) + box("djmd", ints(0, 1, 0))) +
            box("stsc", ints(0, 1, 1, 1, 1)) + box("stts", ints(0, 1, 2, 1000)) +
            box("stco", ints(0, 2, offset, offset + first.size)) + box("stsz", ints(0, 0, 2, first.size, second.size))
        val media = box("mdhd", ints(0, 0, 0, 1000, 2000, 0)) + box("minf", box("stbl", samples))
        val movie = box("mvhd", ints(0, (EPOCH + 2082844800L).toInt(), 0, 1000, 2000)) +
            box("trak", box("mdia", media)) + box("udta", box("free", ints(123))) + box("meta", ints(456))
        return header + box("mdat", first + second) + box("moov", movie)
    }

    private companion object { const val EPOCH = 1577836800L }
}
