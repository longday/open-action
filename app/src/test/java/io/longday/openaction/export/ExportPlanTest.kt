package io.longday.openaction.export

import io.longday.openaction.export.Scenario.Companion.GB
import io.longday.openaction.ui.ExportActivity
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class ExportPlanTest {
    private fun clip(time: Int, bytes: Long, folder: String = "DJI_001") =
        Clip("DCIM/$folder/DJI_202601010000${time}_0001_D.MP4", bytes, "$folder/$time")

    private fun plan(room: Long, part: Long?, vararg bytes: Long, partial: Map<String, Long> = emptyMap()) =
        ExportPlan(bytes.mapIndexed { index, size -> clip(10 + index, size) }, partial, room, Scenario("", "", gps = part != null, partBytes = part)::reserve)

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
        // 1 + 4 GB moved, 4 GB for the result, 1.5 GB for a cut part.
        assertEquals(2, plan(10 * GB + GB / 2, GB * 3 / 2, GB, 4 * GB).proposal().size)
        assertEquals(1, plan(10 * GB + GB / 2 - 1, GB * 3 / 2, GB, 4 * GB).proposal().size)
        // Nothing is cut when the largest file is within the limit.
        assertEquals(2, plan(9 * GB, 5 * GB, GB, 4 * GB).proposal().size)
    }

    @Test fun eachSettingProcessesOnlyTheFilesItConcerns() {
        val video = clip(10, 4 * GB)
        val photo = Clip("DCIM/DJI_001/DJI_20260101000010_0001_D.JPG", 4 * GB, "photo")
        fun reserves(scenario: Scenario) = listOf(video, photo).map { if (scenario.processes(it)) scenario.reserve(it) else null }
        assertEquals(listOf(null, null), reserves(Scenario("", "")))
        assertEquals(listOf(4 * GB, null), reserves(Scenario("", "", gps = true)))
        assertEquals(listOf(7 * GB, null), reserves(Scenario("", "", partBytes = 3 * GB)))
        assertEquals(listOf(null, null), reserves(Scenario("", "", partBytes = 5 * GB)))
        assertEquals(listOf(4 * GB, 4 * GB), reserves(Scenario("", "", folder = "tree")))
        assertEquals(listOf(7 * GB, 4 * GB), reserves(Scenario("", "", folder = "tree", partBytes = 3 * GB)))
    }

    @Test fun partSizeIsExactWithAPointOrAComma() {
        assertEquals(3_950_000_000L, ExportActivity.bytes("3.95"))
        assertEquals(1_234_567_890L, ExportActivity.bytes("1,23456789"))
        assertEquals("1.23456789", ExportActivity.gigabytes(1_234_567_890))
        assertEquals(100_000_000L, ExportActivity.bytes("0,1"))
        for (bad in listOf("", "0", "0.0999", "1.2.3", ",", "99999999999")) assertNull(bad, ExportActivity.bytes(bad))
    }

    @Test fun selectionStopsAtTheFirstFileThatDoesNotFit() {
        assertEquals(listOf("DJI_001/10"), plan(35, null, 10, 30, 5).proposal().map { it.location })
        val none = plan(5, null, 10, 1)
        assertTrue(none.proposal().isEmpty())
        assertEquals(5, none.needed(none.clips.take(1)) - none.room)
    }

    @Test fun exportedFilesAreNotProposedButCanBeChosen() {
        val clips = listOf(clip(10, 10), clip(11, 30), clip(12, 5))
        val plan = ExportPlan(clips, emptyMap(), 40, { 0 }, mapOf("DJI_001/10" to null))
        assertEquals(listOf("DJI_001/11", "DJI_001/12"), plan.proposal().map { it.location })
        assertEquals(45, plan.needed(clips))
    }

    @Test fun temporarySpaceIsCountedApartFromTheSize() {
        val clips = listOf(clip(10, 10), clip(11, 30))
        val plan = ExportPlan(clips, emptyMap(), 100, { it.bytes })
        assertEquals(listOf(30L, 70L), listOf(plan.temporary(clips), plan.needed(clips)))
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

    @Test fun scenarioChoosesOriginalsPreviewsOrBoth() {
        for ((extension, small) in listOf("MP4" to "LRF", "MP4" to "XRF")) {
            val original = Clip("DCIM/DJI_001/DJI_20260101000010_0001_D.$extension", 10, "big")
            val preview = Clip("DCIM/DJI_001/DJI_20260101000010_0001_D.$small", 1, "small", previewOf = "big")
            // Deleting the original can take the preview along, so that one is copied first.
            val clips = listOf(original, preview).sortedWith(Clip.oldestFirst)
            assertEquals(listOf(preview, original), clips)
            fun copied(files: Scenario.Files) = clips.filter(Scenario("", "", files = files)::copies)
            assertEquals(listOf(original), copied(Scenario.Files.ORIGINALS))
            assertEquals(listOf(preview), copied(Scenario.Files.PREVIEWS))
            assertEquals(clips, copied(Scenario.Files.BOTH))
        }
    }

    @Test fun previewsAloneNeverDeleteFromTheCamera() {
        for (files in Scenario.Files.entries) {
            assertEquals(files != Scenario.Files.PREVIEWS, Scenario("", "", delete = true, files = files).deletes)
            assertFalse(Scenario("", "", files = files).deletes)
        }
        assertFalse(Scenario("", "", delete = true).needsPreviews)
        assertTrue(Scenario("", "", delete = true, deletePreviews = false).needsPreviews)
    }
}
