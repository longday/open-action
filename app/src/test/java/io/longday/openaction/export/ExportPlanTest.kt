package io.longday.openaction.export

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class ExportPlanTest {
    private fun clip(time: Int, bytes: Long, folder: String = "DJI_001") =
        Clip("DCIM/$folder/DJI_202601010000${time}_0001_D.MP4", bytes, "$folder/$time")

    private fun plan(room: Long, part: Long?, vararg bytes: Long, partial: Map<String, Long> = emptyMap()) =
        ExportPlan(bytes.mapIndexed { index, size -> clip(10 + index, size) }, partial, room, part)

    @Test fun limitLeavesTheRestOfThePhoneFree() {
        val limit = StorageLimit(1000, 90)
        assertEquals(0, limit.room(100))
        assertEquals(19, limit.room(119))
        assertEquals(-1, limit.room(99))
    }

    @Test fun withoutProcessingOnlyTheFilesCount() {
        assertEquals(3, plan(60, null, 10, 20, 30).proposal().size)
        assertEquals(2, plan(59, null, 10, 20, 30).proposal().size)
    }

    @Test fun processingNeedsRoomForTheLargestResultAndOnePart() {
        // 10 + 40 moved, 40 for the result, 15 for a cut part.
        assertEquals(2, plan(105, 15, 10, 40).proposal().size)
        assertEquals(1, plan(104, 15, 10, 40).proposal().size)
        // Nothing is cut when the largest file is within the limit.
        assertEquals(2, plan(90, 40, 10, 40).proposal().size)
    }

    @Test fun selectionStopsAtTheFirstFileThatDoesNotFit() {
        assertEquals(listOf("DJI_001/10"), plan(35, null, 10, 30, 5).proposal().map { it.location })
        val none = plan(5, null, 10, 1)
        assertTrue(none.proposal().isEmpty())
        assertEquals(5, none.needed(none.clips.take(1)) - none.room)
    }

    @Test fun partialFileNeedsOnlyItsRest() {
        assertEquals(1, plan(4, null, 10, partial = mapOf("DJI_001/10" to 6L)).proposal().size)
        assertEquals(0, plan(3, null, 10, partial = mapOf("DJI_001/10" to 6L)).proposal().size)
    }

    @Test fun recordingTimeOrdersFilesFromDifferentFolders() {
        val clips = listOf(clip(30, 1, "A"), clip(10, 1, "B"), clip(20, 1, "A"))
        assertEquals(listOf("B/10", "A/20", "A/30"), clips.sortedWith(Clip.oldestFirst).map { it.location })
    }

    private val saved = HashMap<String, Set<String>>()
    private val records = ExportRecords({ saved[it].orEmpty() }, { key, value -> saved[key] = value })
    private fun bytes(value: Int) = { _: Long, size: Int -> ByteArray(size) { value.toByte() } }

    @Test fun recordMatchesOnlyTheSamePathSizeAndContent() {
        val first = clip(10, 500_000)
        assertFalse(records.contains(first) { _, _ -> error("nothing to compare") })
        records.add(first, Samples.digest(first.bytes, bytes(1)))
        assertTrue(records.contains(first, bytes(1)))
        // The other connection names the same file by another location.
        assertTrue(records.contains(Clip(first.path, first.bytes, "usb"), bytes(1)))
        assertFalse(records.contains(first, bytes(2)))
        assertFalse(records.contains(clip(10, 500_001), bytes(1)))
        assertFalse(records.contains(clip(11, 500_000), bytes(1)))
        records.add(first, Samples.digest(first.bytes, bytes(2)))
        assertTrue(records.contains(first, bytes(1)))
        assertTrue(records.contains(first, bytes(2)))
    }

    @Test fun unreadableFileIsNewButALostCameraStopsTheRun() {
        val clip = clip(10, 5)
        records.add(clip, "known")
        assertFalse(records.contains(clip) { _, _ -> throw IOException() })
        assertThrows(SourceLost::class.java) { records.contains(clip) { _, _ -> throw SourceLost() } }
    }

    @Test fun samplesCoverStartMiddleAndEnd() {
        val data = ByteArray(300_000)
        val read = { offset: Long, size: Int -> data.copyOfRange(offset.toInt(), offset.toInt() + size) }
        val digest = Samples.digest(300_000, read)
        for (at in listOf(0, 150_000, 299_999)) {
            data[at] = 1
            assertNotEquals(digest, Samples.digest(300_000, read))
            data[at] = 0
        }
        assertEquals(digest, Samples.digest(300_000, read))
    }

    @Test fun usbFoldersLeadToTheSamePathAsWifi() {
        assertEquals("1A-2B:DCIM", UsbSource.mediaFolder("1A-2B:"))
        assertEquals("1A-2B:DCIM", UsbSource.mediaFolder("1A-2B:DCIM"))
        assertEquals("1A-2B:DCIM/DJI_001", UsbSource.mediaFolder("1A-2B:DCIM/DJI_001"))
        assertEquals("1A-2B:Copy/DCIM", UsbSource.mediaFolder("1A-2B:Copy"))
        assertEquals("DCIM/DJI_001/a.MP4", UsbSource.cameraPath("1A-2B:DCIM/DJI_001/a.MP4"))
        assertNull(UsbSource.cameraPath("1A-2B:Other/a.MP4"))
        assertEquals("1A-2B:DCIM/DJI_001/a.LRF", UsbSource.preview("1A-2B:DCIM/DJI_001/a.MP4"))
        assertNull(UsbSource.preview("1A-2B:DCIM/DJI_001/a.JPG"))
        assertEquals(listOf("1A-2B:MISC/THM/DJI_001/a.THM", "1A-2B:MISC/THM/DJI_001/a.SCR"), UsbSource.thumbnails("1A-2B:DCIM/DJI_001/a.MP4"))
    }
}
