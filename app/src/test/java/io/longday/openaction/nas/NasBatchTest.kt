package io.longday.openaction.nas

import io.longday.openaction.core.CameraFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files

class NasBatchTest {
    @get:Rule val temp = TemporaryFolder()
    private val first = NasOriginal(CameraFile("DCIM/A.MP4", "", sizeBytes = 999), 4)
    private val second = NasOriginal(CameraFile("DCIM/B.MP4", ""), 3)

    @Test fun spaceIncludesPendingCopyWithoutOverflow() {
        val batch = NasBatch(listOf(first, second))
        assertFalse(batch.fits(10))
        assertTrue(batch.fits(11))
        assertFalse(NasBatch(listOf(NasOriginal(first.file, Long.MAX_VALUE))).fits(Long.MAX_VALUE))
    }

    @Test fun onlyWritesToSelectedPartialsExtendTheIdleDeadline() {
        val batch = NasBatch(listOf(first))
        val root = temp.newFolder().toPath()
        val partial = Files.write(root.resolve("A.MP4.partial"), ByteArray(4))
        batch.collect(root, 0) { _, _ -> fail() }
        Files.setLastModifiedTime(partial, java.nio.file.attribute.FileTime.fromMillis(100))
        batch.collect(root, 119_000) { _, _ -> fail() }
        assertFalse(batch.stalled(120_000))
        Files.write(root.resolve("OTHER.MP4.partial"), ByteArray(4))
        batch.collect(root, 239_000) { _, _ -> fail() }
        assertTrue(batch.stalled(239_000))
    }

    @Test fun preallocationAndCompanionsAreNotOriginals() {
        val root = temp.newFolder().toPath()
        val dir = Files.createDirectories(root.resolve("camera/DCIM/100"))
        val partial = Files.write(dir.resolve("A.MP4.partial"), byteArrayOf(1, 2, 3, 4))
        for (other in listOf("A.LRF", "A.MP4.bak", "C.MP4")) Files.copy(partial, dir.resolve(other))
        val batch = NasBatch(listOf(first))
        batch.collect(root, 0) { _, _ -> fail("Premature publication") }
        assertFalse(batch.complete)
        Files.move(partial, dir.resolve("A.MP4"))
        val published = mutableListOf<String>()
        batch.collect(root, 0) { original, stream ->
            published.add(original.file.path)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), stream.readBytes())
        }
        assertEquals(listOf(first.file.path), published)
        assertTrue(batch.complete)
        assertTrue(Files.exists(dir.resolve("A.LRF")))
    }

    @Test fun interruptedPublicationRetainsOnlyUnfinishedSelectionForRetry() {
        val root = temp.newFolder().toPath()
        val batch = NasBatch(listOf(first, second))
        Files.write(root.resolve("A.MP4"), ByteArray(4))
        val saved = mutableListOf<String>()
        batch.collect(root, 0) { clip, _ -> saved.add(clip.file.path) }
        Files.write(root.resolve("A.MP4"), ByteArray(4))
        Files.write(root.resolve("B.MP4"), ByteArray(3))
        assertThrows(IOException::class.java) {
            batch.collect(root, 0) { clip, _ -> assertSame(second, clip); throw IOException("Full") }
        }
        assertEquals(listOf(second), batch.remaining.toList())
        batch.collect(root, 0) { clip, _ -> saved.add(clip.file.path) }
        assertEquals(listOf(first.file.path, second.file.path), saved)
        assertTrue(batch.complete)
    }

    @Test fun refuseWrongLengthsDuplicateNamesAndLinks() {
        val batch = NasBatch(listOf(first))
        val root = temp.newFolder().toPath()
        val path = root.resolve("A.MP4")
        val outside = Files.write(temp.newFile().toPath(), ByteArray(4))
        Files.createSymbolicLink(path, outside)
        batch.collect(root, 0) { _, _ -> fail("Followed a link") }
        Files.delete(path)
        for (size in listOf(3, 5)) {
            Files.write(path, ByteArray(size))
            assertThrows(IOException::class.java) { batch.collect(root, 0) { _, _ -> fail("Wrong size") } }
        }
        Files.write(path, ByteArray(4))
        Files.copy(path, Files.createDirectory(root.resolve("other")).resolve("A.MP4"))
        assertThrows(IOException::class.java) { batch.collect(root, 0) { _, _ -> fail("Ambiguous source") } }
        assertThrows(IllegalArgumentException::class.java) {
            NasBatch(listOf(first, NasOriginal(CameraFile("other/a.mp4", ""), 4)))
        }
        assertFalse(batch.complete)
    }
}
