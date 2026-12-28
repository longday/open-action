package io.longday.openaction.dcf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * KonradIT/osmosis @ 9484c4084a30aec7abf4e1e8c66182704bd8b482, manifests/:
 * the 463-byte list from action1_7.bin (without the session packets), and the hex-decoded
 * action1_16_first_chunk.hex and action1_30_bursts.hex. No transport or path inferred.
 */
class Action1ManifestTest {
    private fun list(count: Int) =
        javaClass.classLoader!!.getResourceAsStream("manifests/action1_$count.bin")!!.use { it.readBytes() }

    @Test fun shortVideoIsNotSavedAsAPhoto() {
        val records = DcfRecords.decodeAction1(list(7))!!
        assertEquals(7, records.map { it.fileIndex }.distinct().size)
        assertEquals(0x640251L, records.first().fileIndex)
        assertEquals(0x640241L, records.last().fileIndex)
        assertEquals(1, records[4].durationSec) // 667 ms on the camera
        assertTrue(records.all { it.toCameraFile().isVideo })
    }

    @Test fun burstsHaveOneEntryPerRepresentativeNotPerFrame() {
        val small = DcfRecords.decodeAction1(list(16))!!
        assertEquals(14, small.size)
        assertEquals(4, small.count { !it.toCameraFile().isVideo })
        val large = DcfRecords.decodeAction1(list(30))!!
        assertEquals(16, large.size)
        assertEquals(10, large.count { !it.toCameraFile().isVideo })
    }

    @Test fun missingTailIsNotMistakenForGroupedFrames() {
        val bytes = list(30)
        assertNull(DcfRecords.decodeAction1(bytes.copyOf(918))) // first chunk only
        assertNull(DcfRecords.decodeAction1(bytes.copyOf(bytes.size - 1)))
        assertNull(DcfRecords.decodeAction1(bytes.apply { this[4] = 0 }))
    }

    @Test fun unknownTypeCannotBecomeAnInventedPhotoOrVideo() {
        assertNull(DcfRecords.decodeAction1(list(7).apply { this[8 + 16] = 0x7f }))
    }
}
