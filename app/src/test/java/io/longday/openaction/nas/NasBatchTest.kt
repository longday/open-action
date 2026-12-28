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
    private fun job(id: String, bytes: Long): NasJob {
        val stem = "DCIM/DJI_001/DJI_$id"
        val file = CameraFile("$stem.MP4", "", sizeBytes = 999, proxyPath = "$stem.LRF")
        return NasJob(NasOriginal(file, bytes), 2)
    }
    private val first = job("A", 4)
    private val second = job("B", 3)
    private val root by lazy { temp.newFolder().toPath() }
    private val dir by lazy { Files.createDirectories(root.resolve("OpenAction/Action6/DJI_001")) }
    private fun put(name: String, size: Int) = Files.write(dir.resolve(name), ByteArray(size))

    @Test fun spaceIncludesBothProxiesAndPendingCopyWithoutOverflow() {
        val batch = NasBatch(listOf(first, second))
        assertFalse(batch.fits(14))
        assertTrue(batch.fits(15))
        assertFalse(NasBatch(listOf(job("C", Long.MAX_VALUE))).fits(Long.MAX_VALUE))
    }

    @Test fun onlyWritesToSelectedPartialsExtendTheIdleDeadline() {
        val batch = NasBatch(listOf(first))
        val partial = put("DJI_A.MP4.partial", 4)
        batch.collect(root, 0) { _, _ -> fail() }
        Files.setLastModifiedTime(partial, java.nio.file.attribute.FileTime.fromMillis(100))
        batch.collect(root, 119_000) { _, _ -> fail() }
        assertFalse(batch.stalled(120_000))
        put("OTHER.MP4.partial", 4)
        batch.collect(root, 239_000) { _, _ -> fail() }
        assertTrue(batch.stalled(239_000))
        batch.beginAttempt()
        batch.collect(root, 400_000) { _, _ -> fail() }
        assertFalse(batch.stalled(400_001))
    }

    @Test fun preallocationAndCompanionsAreNotOriginals() {
        val partial = Files.write(dir.resolve("DJI_A.MP4.partial"), byteArrayOf(1, 2, 3, 4))
        put("DJI_A.LRF", 2)
        for (other in listOf("DJI_A.MP4.bak", "DJI_C.MP4")) Files.copy(partial, dir.resolve(other))
        val batch = NasBatch(listOf(first))
        batch.collect(root, 0) { _, _ -> fail("Premature publication") }
        assertFalse(batch.complete)
        Files.move(partial, dir.resolve("DJI_A.MP4"))
        val published = mutableListOf<String>()
        batch.collect(root, 0) { original, stream ->
            published.add(original.file.path)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), stream.readBytes())
        }
        assertEquals(listOf(first.original.file.path), published)
        assertTrue(batch.complete)
        assertTrue(Files.exists(dir.resolve("DJI_A.LRF")))
    }

    @Test fun originalFirstKeepsReceiverOpenUntilMatchingPreviewFinishes() {
        val batch = NasBatch(listOf(first))
        put("DJI_A.MP4", 4)
        put("DJI_B.LRF", 2)
        val partial = put("DJI_A.LRF.partial", 2)
        batch.collect(root, 0) { _, _ -> fail() }
        assertFalse(batch.complete)
        Files.move(partial, dir.resolve("DJI_A.LRF"))
        val published = mutableListOf<NasOriginal>()
        batch.collect(root, 1000) { clip, _ -> published.add(clip) }
        assertEquals(listOf(first.original), published)
        assertTrue(batch.complete)
    }

    @Test fun growingFinalNamedPreviewKeepsOnlyAnActiveTransferAlive() {
        val batch = NasBatch(listOf(first))
        put("DJI_A.MP4", 4)
        put("DJI_A.LRF", 0)
        batch.collect(root, 0) { _, _ -> fail() }
        put("DJI_A.LRF", 1)
        batch.collect(root, 119_000) { _, _ -> fail() }
        batch.collect(root, 120_000) { _, _ -> fail() }
        assertFalse(batch.stalled(120_000))
        batch.collect(root, 239_000) { _, _ -> fail() }
        assertTrue(batch.stalled(239_000))
        put("DJI_A.LRF", 2)
        batch.collect(root, 240_000) { item, _ -> assertSame(first.original, item) }
        assertTrue(batch.complete)
    }

    @Test fun interruptedPublicationRetainsOnlyUnfinishedSelectionForRetry() {
        val batch = NasBatch(listOf(first, second))
        put("DJI_A.MP4", 4)
        put("DJI_A.LRF", 2)
        val saved = mutableListOf<NasOriginal>()
        batch.collect(root, 0) { clip, _ -> saved.add(clip) }
        put("DJI_A.MP4", 4)
        put("DJI_B.MP4", 3)
        put("DJI_B.LRF", 2)
        assertThrows(IOException::class.java) {
            batch.collect(root, 0) { clip, _ -> assertSame(second.original, clip); throw IOException("Full") }
        }
        assertEquals(listOf(second), batch.remaining.toList())
        batch.collect(root, 0) { clip, _ -> saved.add(clip) }
        assertEquals(listOf(first.original, second.original), saved)
        assertTrue(batch.complete)
    }

    @Test fun refuseWrongLengthsDuplicateNamesAndLinks() {
        val batch = NasBatch(listOf(first))
        val path = dir.resolve("DJI_A.MP4")
        val outside = Files.write(temp.newFile().toPath(), ByteArray(4))
        put("DJI_A.LRF", 2)
        Files.createSymbolicLink(path, outside)
        batch.collect(root, 0) { _, _ -> fail("Followed a link") }
        Files.delete(path)
        for (size in listOf(3, 5)) {
            Files.write(path, ByteArray(size))
            assertThrows(IOException::class.java) { batch.collect(root, 0) { _, _ -> fail("Wrong size") } }
        }
        put("DJI_A.MP4", 4)
        put("DJI_A.LRF", 3)
        assertThrows(IOException::class.java) { batch.collect(root, 0) { _, _ -> fail("Oversized preview") } }
        put("DJI_A.LRF", 2)
        Files.move(path, root.resolve("DJI_A.MP4"))
        assertThrows(IOException::class.java) { batch.collect(root, 0) { _, _ -> fail("Wrong directory") } }
        assertThrows(IllegalArgumentException::class.java) { NasBatch(listOf(first, job("a", 4))) }
        assertFalse(batch.complete)
    }
}
