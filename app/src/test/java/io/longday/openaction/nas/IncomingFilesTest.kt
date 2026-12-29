package io.longday.openaction.nas

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IncomingFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val root by lazy { temp.newFolder().toPath() }
    private val dir by lazy { Files.createDirectories(root.resolve("OpenAction/Action6/DJI_001")) }
    private val files by lazy { IncomingFiles(root) }
    private fun put(name: String, size: Int): Path = Files.write(dir.resolve(name), ByteArray(size))
    private fun complete() = files.scan().filter { it.complete }.map { it.name }

    @Test fun partialIsNeverCompleteAndKeepsTheCameraPath() {
        put("DJI_1_D.MP4.1c409208.partial", 4)
        files.scan()
        val file = files.scan().single()
        assertFalse(file.complete)
        assertEquals("DCIM/DJI_001/DJI_1_D.MP4", file.remote)
        assertEquals(4, file.bytes)
    }

    @Test fun finalNameCompletesOnlyWhenItsSizeHolds() {
        val path = put("DJI_1_D.MP4", 0)
        assertEquals(emptyList<String>(), complete())
        assertEquals("empty", emptyList<String>(), complete())
        Files.write(path, ByteArray(3))
        assertEquals("grew", emptyList<String>(), complete())
        assertEquals(listOf("DJI_1_D.MP4"), complete())
    }

    @Test fun previewsAreNotOriginalsButPhotosAre() {
        put("DJI_1_D.LRF", 1)
        put("DJI_2_D.JPG", 1)
        put("DJI_2_D.DNG", 1)
        assertEquals(mapOf("DJI_1_D.LRF" to false, "DJI_2_D.JPG" to true, "DJI_2_D.DNG" to true),
            files.scan().associate { it.name to it.original })
    }

    @Test fun linksAndUnexpectedNamesAreIgnored() {
        val outside = Files.write(temp.newFile().toPath(), ByteArray(4))
        Files.createSymbolicLink(dir.resolve("DJI_1_D.MP4"), outside)
        put("DJI_1_D.MP4.bak", 4)
        put(".hidden.MP4", 4)
        assertTrue(files.scan().isEmpty())
    }

    @Test fun limitCountsTheRestOfEveryFileAndCopiesOfTheLargest() {
        assertEquals(0, StorageLimit.needed(emptyList(), true))
        val files = listOf(4L to 10L, 0L to 3L)
        assertEquals(6 + 3 + 10, StorageLimit.needed(files, false))
        assertEquals(6 + 3 + 30, StorageLimit.needed(files, true))
        // An unknown length is at least what already arrived.
        assertEquals(7, StorageLimit.needed(listOf(7L to 0L), false))
    }

    @Test fun limitIsExactAndReopensOnlyWithRoomForTheWholeFile() {
        val limit = StorageLimit(1000, 90)
        assertTrue(limit.allows(100, 0))
        assertFalse(limit.allows(99, 0))
        assertTrue(limit.allows(119, 19))
        assertFalse(limit.allows(118, 19))
        assertTrue(StorageLimit(Long.MAX_VALUE, 1).allows(Long.MAX_VALUE, 0))
    }
}
