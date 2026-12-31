package io.longday.openaction.net

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordingTimeTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun aPartIsDatedByItsPlaceInTheRecording() {
        for (long in listOf(false, true)) {
            assertArrayEquals(movie(SHOT + 754, false), restore(movie(SHOT, long), movie(EXPORTED, false), 754_900_000))
            assertArrayEquals(movie(SHOT, true), restore(movie(SHOT, long), movie(EXPORTED, true), 0))
        }
    }

    @Test fun anUndatedRecordingChangesNothing() {
        for (time in listOf(0L, EPOCH)) assertArrayEquals(movie(EXPORTED, false), restore(movie(time, false), movie(EXPORTED, false), 5_000_000))
    }

    private fun restore(source: ByteArray, part: ByteArray, startUs: Long): ByteArray {
        val file = file(part)
        RandomAccessFile(file(source), "r").use { from ->
            val shot = RecordingTime.shot { offset, size ->
                ByteBuffer.allocate(size).also { from.channel.read(it, offset) }.apply { flip() }
            }
            RandomAccessFile(file, "rw").use { RecordingTime.restore(shot, it.channel, it.channel, startUs) }
        }
        return file.readBytes()
    }

    private fun file(bytes: ByteArray): File = temp.newFile().apply { writeBytes(bytes) }

    /** The media holds bytes that look like a header, and its size takes 64 bits. */
    private fun movie(time: Long, long: Boolean): ByteArray {
        fun header(type: String) = box(type, if (long) ints(1 shl 24) + longs(time, time) + ints(7, 8) else ints(0, time.toInt(), time.toInt(), 7, 8))
        val fake = box("mvhd", ints(0, 1, 2, 3, 4))
        val media = ints(1) + "mdat".toByteArray() + longs(16L + fake.size) + fake
        val track = box("trak", header("tkhd") + box("mdia", header("mdhd") + box("minf", fake)))
        return box("ftyp", ints(5)) + media + box("moov", header("mvhd") + track + track)
    }

    private fun ints(vararg values: Int) = ByteBuffer.allocate(values.size * 4).apply { values.forEach { putInt(it) } }.array()
    private fun longs(vararg values: Long) = ByteBuffer.allocate(values.size * 8).apply { values.forEach { putLong(it) } }.array()
    private fun box(type: String, body: ByteArray) = ints(body.size + 8) + type.toByteArray() + body

    private companion object {
        const val EPOCH = 2_082_844_800L
        const val SHOT = EPOCH + 1_798_656_646
        const val EXPORTED = EPOCH + 1_798_700_000
    }
}
