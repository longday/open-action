package io.longday.openaction.net

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VideoIndexTest {
    @get:Rule val temp = TemporaryFolder()
    private val cost = PartPlanner.SAMPLE_BYTES.toInt()

    private fun ints(vararg values: Int) = ByteBuffer.allocate(values.size * 4).apply { values.forEach(::putInt) }.array()
    private fun box(type: String, vararg body: ByteArray) = body.sumOf { it.size }.let { size ->
        ints(size + 8) + type.toByteArray() + body.fold(byteArrayOf(), ByteArray::plus)
    }

    /** [ticks] of every sample in a scale of 1000 per second. */
    private fun track(type: String, ticks: Int, sizes: IntArray, vararg extra: ByteArray) = box("trak", box("mdia",
        box("mdhd", ints(0, 0, 0, 1000, 0, 0)), box("hdlr", ints(0, 0), type.toByteArray(), ints(0, 0, 0)),
        box("minf", box("stbl", box("stts", ints(0, 1, sizes.size, ticks)), box("stsz", ints(0, 0, sizes.size, *sizes)), *extra))))

    private fun cuts(limit: Long, vararg tracks: ByteArray): List<Long?>? {
        val file = temp.newFile().apply { writeBytes(box("mdat", ints(1)) + box("moov", *tracks)) }
        return file.inputStream().use { input -> VideoIndex.plan(input.channel, limit) {} }?.map { it.endUs }
    }

    private fun size(bytes: Int) = bytes - cost

    @Test fun cutsAtSyncSamplesAndCountsAudioByItsTime() {
        val video = track("vide", 500, IntArray(6) { size(200) }, box("stss", ints(0, 3, 1, 3, 5)))
        assertEquals(listOf(2_000_000L, null), cuts(800, video))
        // The third second of sound no longer fits.
        val audio = track("soun", 1000, IntArray(3) { size(100) })
        assertEquals(listOf(1_000_000L, 2_000_000L, null), cuts(900, video, audio))
        assertEquals(listOf(2_000_000L, null), cuts(1000, video, audio))
    }

    @Test fun usesPresentationTimes() {
        val video = track("vide", 500, IntArray(4) { size(200) }, box("stss", ints(0, 2, 1, 3)), box("ctts", ints(0, 2, 2, 100, 2, 300)))
        assertEquals(listOf(1_300_000L, null), cuts(400, video))
    }

    @Test fun leavesOtherLayoutsToTheExtractor() {
        val video = track("vide", 500, IntArray(4) { size(200) })
        assertNull(cuts(400, video, video))
        assertNull(cuts(400, track("soun", 500, intArrayOf(5))))
        assertNull(cuts(400, track("vide", 500, intArrayOf(5, 0))))
    }
}
