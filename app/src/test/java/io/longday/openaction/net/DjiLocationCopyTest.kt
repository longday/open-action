package io.longday.openaction.net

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
import java.io.RandomAccessFile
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
        val moov = result.body("moov")
        val original = input.body("moov")
        assertArrayEquals(input.body("mdat"), result.body("mdat"))
        assertEquals(input.size - original.size, result.size - moov.size)
        for (atom in listOf("mvhd", "trak")) assertArrayEquals(original.body(atom), moov.body(atom))
        assertArrayEquals(original.body("udta").body("meta"), moov.body("udta").body("meta"))
        assertDualLocation(moov, "+10.00000-005.00000+0.000/")
    }

    @Test fun searchesAfterFrozenClockEvenIfItsJumpMatchesElapsedTime() {
        val bytes = movie(
            sample(), sample(), sample(), sample(), sample(),
            sample(lat = -8.123456, lon = 179.987654, time = "00:00:05", schema = null),
            sample(time = "00:00:06", schema = null),
        )
        assertEquals("-08.12346+179.98765+0.000/", find(bytes))
        assertEquals("-08.12346+179.98765+0.000/", find(bytes, 4_000_000))
        assertEquals("+10.00000-005.00000+0.000/", find(bytes, 0, 5_000_000))
    }

    @Test fun cameraClockAnHourOffDoesNotHideLiveGps() {
        val bytes = movie(sample(time = "01:00:00"), sample(lat = 11.0, time = "01:00:01"))
        val source = temp.newFile().apply { writeBytes(bytes) }
        source.inputStream().use {
            assertTrue(DjiLocationCopy.find(it.channel, 0, Long.MAX_VALUE) {}!!.live)
            assertEquals(listOf(10.0 to EPOCH * 1000), DjiLocationCopy.track(it.channel) {}!!.fixes.map { fix -> fix.lat to fix.atMs })
        }
        assertEquals("+10.00000-005.00000+0.000/", find(bytes))
    }

    @Test fun ignoresBadInitialPointsAndFindsLateSchemaLessFix() {
        val initial = Array(70) { sample(time = null) }
        val bytes = movie(
            *initial, sample(time = "00:01:12", lat = 99.0),
            sample(lat = 0.0, lon = 23.0, time = "00:01:13", schema = null),
            sample(time = "00:01:14", schema = null),
        )
        assertEquals("+00.00000+023.00000+0.000/", find(bytes))
        assertNull(find(bytes, 0, 71_000_000))
    }

    @Test fun prefersThePointAfterAClockJump() {
        val bytes = movie(
            sample(), sample(time = "00:00:02", lat = -34.0),
            sample(time = "00:00:03"),
        )
        assertEquals("-34.00000-005.00000+0.000/", find(bytes))
        assertEquals("-34.00000-005.00000+0.000/", find(bytes, 0, 2_000_000))
        assertEquals("+10.00000-005.00000+0.000/", find(bytes, 0, 1_000_000))
    }

    @Test fun absentPositionOrUnidentifiedTelemetryGivesNoLocation() {
        val schemaOnly = sample().let { it.copyOf(it[1].toInt() + 2) }
        assertNull(find(movie(schemaOnly, schemaOnly)))
        assertNull(find(movie(sample(schema = null), sample(schema = null, time = "00:00:01"))))
    }

    @Test fun verifiesEachPartIndependentlyOnHalfOpenTimeline() {
        val bytes = movie(
            sample(), sample(time = "00:00:01", schema = null), sample(time = null, schema = null),
            sample(lat = 12.0, time = "00:00:03", schema = null),
            sample(lat = 13.0, time = "00:00:04", schema = null),
        )
        assertEquals("+10.00000-005.00000+0.000/", find(bytes, 0, 2_000_000))
        assertEquals("+12.00000-005.00000+0.000/", find(bytes, 3_000_000, 4_000_001))
        assertNull(find(bytes, 2_000_000, 3_000_000))
        assertEquals("+13.00000-005.00000+0.000/", find(bytes, 3_000_001, 5_000_000))
        assertEquals("+12.00000-005.00000+0.000/", find(bytes, 3_000_000, 4_000_000))
        assertNull(find(bytes, 0, 0))
    }

    @Test fun readsExtendedMediaWithChunkOffsetsAboveFourGiB() {
        val src = temp.newFile()
        val first = sample()
        val second = sample(time = "00:00:01")
        val offset = 0x1_0000_0010L
        RandomAccessFile(src, "rw").use { file ->
            file.write(ints(1) + "mdat".toByteArray())
            file.writeLong(offset + first.size + second.size)
            file.seek(offset)
            file.write(first)
            file.write(second)
            file.write(movie(first, second, start = offset).let { box("moov", it.body("moov")) })
            assertEquals("+10.00000-005.00000+0.000/", DjiLocationCopy.find(file.channel, 0, Long.MAX_VALUE) {}?.text)
        }
    }

    @Test fun tagsFastStartMuxerOutputWithoutMovingMediaOrReindexingAndroidKeys() {
        val location = "+00.00000-123.45678+0.000/"
        val existing = box("mdta", "com.android.version".toByteArray())
        val version = ints(26, 1) + box("data", ints(1, 0) + "36".toByteArray())
        for (flags in listOf(byteArrayOf(), ints(0))) {
            val meta = flags + box("hdlr", ints(0, 0, 0x6d647461, 0, 0, 0)) +
                box("keys", ints(0, 1) + existing) + box("ilst", version)
            val head = box("ftyp", "mp42".toByteArray())
            val video = box("mdat", ints(42, 48))
            val padding = box("free", ints(77))
            val offset = head.size + 8 + 20 + 8 + meta.size + padding.size + 8
            val track = box("stco", ints(0, 1, offset))
            val source = head + box("moov", track + box("meta", meta)) + padding + video
            val result = tag(source, location)
            assertArrayEquals(video, result.copyOfRange(offset - 8, offset + 8))
            val moov = result.body("moov")
            assertArrayEquals(track.copyOfRange(8, track.size), moov.body("stco"))
            val updated = moov.body("meta").let { it.copyOfRange(flags.size, it.size) }
            assertArrayEquals(version, updated.body("ilst").copyOf(version.size))
            assertArrayEquals(existing, updated.body("keys").copyOfRange(8, 8 + existing.size))
            assertDualLocation(moov, location, 2, flags.size)
            assertThrows(IOException::class.java) { tag(result, location) }
        }
    }

    @Test fun trackHoldsEveryVerifiedFixInUtcAndTheRecordingInterval() {
        val bytes = movie(
            sample(), sample(lat = 11.0, time = "00:00:01"), sample(time = null),
            sample(lat = 12.0, time = "00:00:03"), sample(lat = 13.0, time = "00:00:04"), sample(time = null),
        )
        val track = temp.newFile().apply { writeBytes(bytes) }.inputStream().use { DjiLocationCopy.track(it.channel) {} }!!
        assertEquals(listOf(10.0 to EPOCH * 1000, 12.0 to EPOCH * 1000 + 3000), track.fixes.map { it.lat to it.atMs })
        assertEquals(EPOCH * 1000 to EPOCH * 1000 + 6000, track.startMs to track.endMs)
    }

    @Test fun trackKeepsEverySecondOfALiveClock() {
        val bytes = movie(sample(), sample(lat = 11.0, time = "00:00:01"), sample(lat = 12.0, time = "00:00:02"))
        val track = temp.newFile().apply { writeBytes(bytes) }.inputStream().use { DjiLocationCopy.track(it.channel) {} }!!
        assertEquals(listOf(10.0 to EPOCH * 1000, 11.0 to EPOCH * 1000 + 1000), track.fixes.map { it.lat to it.atMs })
    }

    @Test fun estimateIsUsedOnlyWithoutLiveFixAndLastKnownPointWithoutEstimate() {
        val guess = LocationTag("+01.00000+002.00000+0.000/")
        for ((bytes, estimate, expected) in listOf(
            Triple(movie(sample(), sample(time = "00:00:01")), guess, "+10.00000-005.00000+0.000/"),
            Triple(movie(sample(time = null), sample(time = null)), guess, "+01.00000+002.00000+0.000/"),
            Triple(movie(sample(), sample()), guess, "+01.00000+002.00000+0.000/"),
            Triple(movie(sample(), sample()), null, "+10.00000-005.00000+0.000/"),
        )) {
            val target = temp.newFile()
            temp.newFile().apply { writeBytes(bytes) }.inputStream().use { input ->
                target.outputStream().use { out ->
                    assertTrue(DjiLocationCopy.prepare(input.channel, input.channel, out.channel, 0, Long.MAX_VALUE,
                        { estimate }) {})
                }
            }
            assertDualLocation(target.readBytes().body("moov"), expected)
        }
    }

    @Test fun tagsCutWithoutTelemetryOrExistingMetadata() {
        val input = box("ftyp", "mp42".toByteArray()) + box("mdat", ints(12)) + box("moov", ints(8, 0x66726565))
        val location = "+10.00000-005.00000+0.000/"
        assertDualLocation(tag(input, location).body("moov"), location)
    }

    @Test fun noteFollowsTheLocationInNewAndExistingMetadata() {
        val existing = ints(0) + box("hdlr", ints(0, 0, 0x6d647461, 0, 0, 0)) +
            box("keys", ints(0, 1) + box("mdta", "com.android.version".toByteArray())) +
            box("ilst", ints(26, 1) + box("data", ints(1, 0) + "36".toByteArray()))
        for ((extra, flags, first) in listOf(Triple(byteArrayOf(), 0, 1), Triple(box("meta", existing), 4, 2))) {
            val input = box("ftyp", "mp42".toByteArray()) + box("mdat", ints(12)) + box("moov", ints(8, 0x66726565) + extra)
            val meta = tag(input, "+10.00000-005.00000+0.000/", "Estimated").body("moov").body("meta").let { it.copyOfRange(flags, it.size) }
            val keys = meta.body("keys")
            assertEquals(first + 1, ByteBuffer.wrap(keys).getInt(4))
            val key = box("mdta", "com.apple.quicktime.location.note".toByteArray())
            assertArrayEquals(key, keys.copyOfRange(keys.size - key.size, keys.size))
            val items = meta.body("ilst")
            for ((index, text) in listOf(first to "+10.00000-005.00000+0.000/", first + 1 to "Estimated")) {
                val item = items.body(ints(index).toString(Charsets.ISO_8859_1))
                assertArrayEquals(ints(1, 0) + text.toByteArray(), item.body("data"))
            }
        }
    }

    private fun assertDualLocation(moov: ByteArray, location: String, index: Int = 1, flags: Int = 0) {
        val xyz = moov.body("udta").body("©xyz")
        assertEquals(location.length, ByteBuffer.wrap(xyz).short.toInt())
        assertEquals(location, String(xyz, 4, xyz.size - 4, Charsets.US_ASCII))
        val raw = moov.body("meta")
        val meta = raw.copyOfRange(flags, raw.size)
        assertEquals(0x6d647461, ByteBuffer.wrap(meta.body("hdlr")).getInt(8))
        val keys = meta.body("keys")
        assertEquals(index, ByteBuffer.wrap(keys).getInt(4))
        val key = box("mdta", "com.apple.quicktime.location.ISO6709".toByteArray())
        assertArrayEquals(key, keys.copyOfRange(keys.size - key.size, keys.size))
        val item = meta.body("ilst").body(ints(index).toString(Charsets.ISO_8859_1))
        assertArrayEquals(ints(1, 0) + location.toByteArray(), item.body("data"))
    }

    private fun ByteArray.body(type: String): ByteArray {
        val buffer = ByteBuffer.wrap(this)
        var pos = 0
        var result: ByteArray? = null
        while (pos < size) {
            val length = buffer.getInt(pos)
            assertTrue(length in 8..size - pos)
            if (String(this, pos + 4, 4, Charsets.ISO_8859_1) == type) {
                check(result == null) { "Duplicate $type" }
                result = copyOfRange(pos + 8, pos + length)
            }
            pos += length
        }
        return checkNotNull(result) { "Missing $type" }
    }

    private fun find(bytes: ByteArray, startUs: Long = 0, endUs: Long = Long.MAX_VALUE): String? =
        temp.newFile().apply { writeBytes(bytes) }.inputStream().use {
            DjiLocationCopy.find(it.channel, startUs, endUs) {}?.text
        }

    private fun DjiTimedGps.accept(sample: ByteArray, sampleMs: Long) = read(ByteBuffer.wrap(sample), sampleMs)?.let(::accept)

    private fun tag(bytes: ByteArray, location: String, note: String? = null): ByteArray {
        val target = temp.newFile()
        temp.newFile().apply { writeBytes(bytes) }.inputStream().use { input ->
            target.outputStream().use { DjiLocationCopy.tag(input.channel, it.channel, LocationTag(location, note)) {} }
        }
        return target.readBytes()
    }

    @Test fun rejectsUnknownUnitsOutOfRangeAndMissingCoordinates() {
        for (bad in listOf(
            sample(units = 2), sample(lat = -90.01), sample(lon = 180.01), sample(lat = Double.NaN),
            sample(lon = Double.POSITIVE_INFINITY), sample(lat = 0.0, lon = 0.0), sample(missingLon = true),
            sample(time = null), sample(time = "00:61:01"),
        )) {
            val gps = DjiTimedGps()
            assertNull(gps.accept(bad, 0))
            assertNull(gps.accept(sample(time = "00:00:01"), 1000))
        }
    }

    @Test fun requiresFreshAdvancingClockAtSampleTime() {
        for ((first, next, elapsed) in listOf(
            Triple("00:00:00", "00:00:00", 1000L), // frozen
            Triple("00:00:00", "00:00:01", 10_000L), // too slow
            Triple("00:00:01", "00:00:00", 1000L), // backwards
        )) {
            val gps = DjiTimedGps()
            assertNull(gps.accept(sample(time = first), 0))
            assertNull(gps.accept(sample(time = next), elapsed))
        }
    }

    @Test fun handlesRadiansAndClockQuantizationAfterMissingFix() {
        val gps = DjiTimedGps()
        assertNull(gps.accept(sample(time = null), 0))
        assertNull(gps.accept(sample(lat = Math.PI / 4, lon = 0.0, units = 0, time = "00:00:02"), 500))
        assertEquals("+45.00000+000.00000+0.000/", gps.accept(sample(time = "00:00:03"), 1100)?.text)
    }

    @Test fun fastStartWithoutTelemetryReportsNoLocationInsteadOfAnIoFailure() {
        val out = temp.newFile()
        val bytes = ByteBuffer.allocate(32).putInt(12).put("ftypisom".toByteArray())
            .putInt(8).put("moov".toByteArray()).putInt(12).put("mdatdata".toByteArray()).array()
        assertFalse(export(bytes, out))
        assertEquals(0L, out.length())
    }
    @Test fun noPointDoesNotStartCopy() {
        val out = temp.newFile()
        assertFalse(export(movie(sample(time = null), sample(time = null)), out))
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

    @Test fun preparationPreservesMediaWhenMetadataCannotBeChanged() {
        val valid = movie(sample(), sample(time = "00:00:01"))
        val tagged = tag(valid, "+10.00000-005.00000+0.000/")
        for (bytes in listOf(tagged, movie(sample(schema = "dvtm_ac204.proto"), sample()),
            movie(byteArrayOf(10, 100), sample()), valid + box("uuid", ByteArray(16)))) {
            val target = temp.newFile()
            temp.newFile().apply { writeBytes(bytes) }.inputStream().use { input ->
                target.outputStream().use { out ->
                    assertEquals(false, DjiLocationCopy.prepare(input.channel, input.channel, out.channel, 0, Long.MAX_VALUE) {})
                }
            }
            org.junit.Assert.assertArrayEquals(bytes, target.readBytes())
        }
    }

    @Test fun truncatedMediaAfterFirstWriteDoesNotAppendAnUntaggedCopy() {
        val bytes = movie(sample(), sample(time = "00:00:01")) + box("free", ByteArray(32))
        val source = temp.newFile().apply { writeBytes(bytes) }
        val target = temp.newFile()
        java.io.RandomAccessFile(source, "rw").use { input ->
            target.outputStream().use { out ->
                var prefixSize = 0L
                assertThrows(IOException::class.java) {
                    DjiLocationCopy.prepare(input.channel, input.channel, out.channel, 0, Long.MAX_VALUE) {
                        if (prefixSize == 0L && out.channel.size() > 0) {
                            prefixSize = out.channel.size()
                            input.setLength(prefixSize)
                        }
                    }
                }
                org.junit.Assert.assertTrue(prefixSize > 0)
                assertEquals(prefixSize, target.length())
            }
        }
    }

    @Test fun preparationDoesNotSwallowIoErrorsOrCancellation() {
        val bytes = movie(sample(), sample(time = "00:00:01"))
        val target = temp.newFile()
        temp.newFile().apply { writeBytes(bytes) }.inputStream().use { input ->
            target.outputStream().use { out ->
                for (failure in listOf(IOException("storage unavailable"), CancellationException())) {
                    val thrown = assertThrows(failure.javaClass) {
                        DjiLocationCopy.prepare(input.channel, input.channel, out.channel, 0, Long.MAX_VALUE) { throw failure }
                    }
                    assertEquals(failure, thrown)
                    assertEquals(0L, target.length())
                }
            }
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
        time: String? = "00:00:00", schema: String? = "dvtm_ac206.proto",
    ): ByteArray {
        fun field(n: Int, bytes: ByteArray) = byteArrayOf((8 * n + 2).toByte(), bytes.size.toByte()) + bytes
        fun double(n: Int, v: Double) = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
            .put((8 * n + 1).toByte()).putDouble(v).array()
        val coords = byteArrayOf(8, units.toByte()) + double(2, lat) + if (missingLon) byteArrayOf() else double(3, lon)
        val clock = if (time == null) byteArrayOf() else field(6, field(1, "2020-01-01 $time".toByteArray()))
        val header = if (schema == null) byteArrayOf() else field(1, field(1, field(1, schema.toByteArray())))
        return header + field(3, field(4, field(2, field(1, coords) + clock)))
    }

    private fun ints(vararg values: Int) = ByteBuffer.allocate(values.size * 4).apply { values.forEach { putInt(it) } }.array()
    private fun box(type: String, body: ByteArray) = ints(body.size + 8) + type.toByteArray(Charsets.ISO_8859_1) + body

    private fun movie(vararg frames: ByteArray, start: Long = 20): ByteArray {
        val header = box("ftyp", "isom".toByteArray())
        val count = frames.size
        val wide = start > 0xffffffffL
        var offset = start
        val offsets = ByteBuffer.allocate(count * if (wide) 8 else 4)
        val data = ByteBuffer.allocate(frames.sumOf { it.size })
        for (frame in frames) {
            if (wide) offsets.putLong(offset) else offsets.putInt(offset.toInt())
            offset += frame.size
            data.put(frame)
        }
        val samples = box("stsd", ints(0, 1) + box("djmd", ints(0, 1, 0))) +
            box("stsc", ints(0, 1, 1, 1, 1)) + box("stts", ints(0, 1, count, 1000)) +
            box(if (wide) "co64" else "stco", ints(0, count) + offsets.array()) +
            box("stsz", ints(0, 0, count, *frames.map { it.size }.toIntArray()))
        val duration = count * 1000
        val media = box("mdhd", ints(0, 0, 0, 1000, duration, 0)) + box("minf", box("stbl", samples))
        val metadata = box("meta", ints(0) + box("hdlr", ints(0, 0, 0x6d646972)) + box("ilst", byteArrayOf()))
        val movie = box("mvhd", ints(0, (EPOCH + 2082844800L).toInt(), 0, 1000, duration)) +
            box("trak", box("mdia", media)) + box("udta", metadata)
        return header + box("mdat", data.array()) + box("moov", movie)
    }

    private companion object { const val EPOCH = 1577836800L }
}
