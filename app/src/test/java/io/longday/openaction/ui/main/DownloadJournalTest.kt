package io.longday.openaction.ui.main

import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.TrimRange
import io.longday.openaction.net.MediaDownloader
import io.longday.openaction.net.MediaDownloader.Job
import io.longday.openaction.net.downloadSource
import io.longday.openaction.net.resumeRow
import java.io.IOException
import java.util.Base64
import java.util.zip.CRC32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadJournalTest {
    private val camera = "body:1"
    private val movie = CameraFile("DCIM/clip.MP4", "preview", storage = 1, fileIndex = 50, mtimeEpoch = 12, sizeBytes = 1000)
    private val lead = CameraFile("DCIM/frame_001.JPG", "lead")
    private val member = lead.copy(path = "DCIM/frame_003.JPG", thumbPath = "third")
    private val trim = TrimRange(1050, 8081)
    private val jobs = linkedMapOf(lead.path to Job(member), movie.path to Job(movie, trim))

    private fun restart(prepare: Boolean = false): DownloadQueue {
        val disk = DownloadQueue.capture(camera, jobs, prepare).encode()
        return checkNotNull(DownloadQueue.decode(camera, disk))
    }

    @Test fun incompletePageOrLeadAloneCannotReplaceTheSelectedFrame() {
        val queue = restart()
        assertNull(queue.restore(emptyList()) { false })
        assertNull(queue.restore(listOf(lead, movie)) { false })
        assertNull(queue.restore(listOf(lead, member)) { false })
        assertEquals(listOf(lead.path), queue.items.filter { it.member }.map { it.key })
        val fresh = member.copy(thumbPath = "updated", starred = true)
        val snapshot = checkNotNull(queue.restore(listOf(movie, lead, fresh)) { false })
        assertFalse(snapshot.prepare)
        assertEquals(jobs.keys.toList(), snapshot.jobs.keys.toList())
        assertSame(fresh, snapshot.jobs.getValue(lead.path).file)
        assertEquals(trim, snapshot.jobs.getValue(movie.path).trim)
    }

    @Test fun wrongBodyStorageSegmentOrReplacementAtSamePathIsNotResumed() {
        val queue = restart()
        assertNull(DownloadQueue.decode("body:2", queue.encode()))
        for (other in listOf(movie.copy(storage = 2), movie.copy(fileIndex = 51), movie.copy(segSubIndex = 1),
            movie.copy(sizeBytes = 1001), movie.copy(mtimeEpoch = 13))) {
            assertNull(queue.restore(listOf(member, other)) { false })
            val both = checkNotNull(queue.restore(listOf(member, movie, other)) { false })
            assertSame(movie, both.jobs.getValue(movie.path).file)
        }
    }

    @Test fun damagedTruncatedOrUnknownVersionDoesNotRestoreEvenAPrefix() {
        val encoded = restart().encode()
        for (invalid in listOf("", "123:!", encoded.dropLast(5), "0:" + encoded.substringAfter(':'))) {
            assertNull(DownloadQueue.decode(camera, invalid))
        }
        fun checked(data: ByteArray): String =
            "${CRC32().apply { update(data) }.value}:${Base64.getEncoder().encodeToString(data)}"
        val data = Base64.getDecoder().decode(encoded.substringAfter(':'))
        assertNull(DownloadQueue.decode(camera, checked(data.copyOf(data.size - 1))))
        assertNull(DownloadQueue.decode(camera, checked(data + 0)))
        data[3] = 99
        assertNull(DownloadQueue.decode(camera, checked(data)))
    }

    @Test fun publicationBeforeAcknowledgementSkipsOnlyTheExactCompletedTrim() {
        val queue = restart()
        val receipt = queue.items.last().trimKey
        val otherCut = DownloadQueue.capture(camera, mapOf(movie.path to Job(movie, trim.copy(startMs = 1051))), false)
        assertNotEquals(otherCut.items.single().trimKey, receipt)
        fun restored(pending: Boolean) = queue.restore(listOf(member, movie)) { item ->
            item.trimKey == receipt && MediaDownloader.publishedTrim("content://media/1") { pending }
        }
        assertEquals(jobs, restored(true)?.jobs)
        assertEquals(mapOf(lead.path to Job(member)), restored(false)?.jobs)
        assertTrue(checkNotNull(queue.restore(emptyList()) { true }).jobs.isEmpty())
        assertNull(queue.originals<String> { error("ordinary download must not enter Prepare") })
    }

    @Test fun anEditedPublishedTrimStillCountsButMissingAndPendingRowsRestart() {
        val uri = "content://media/1"
        assertTrue(MediaDownloader.publishedTrim(uri) { false })
        assertFalse(MediaDownloader.publishedTrim(uri) { true })
        assertFalse(MediaDownloader.publishedTrim(uri) { null })
        assertFalse(MediaDownloader.publishedTrim(null) { error("No row was created") })
    }

    @Test(expected = IOException::class)
    fun inconclusiveQueryMustNotAuthorizeAnotherExport() {
        MediaDownloader.publishedTrim("content://media/1") { throw IOException("Provider unavailable") }
    }

    @Test fun prepareUsesOnlySourceBoundPublishedReceiptsEvenIfAcknowledgementWasLost() {
        val source = member.downloadSource(camera)
        val uri = "content://media/external/images/media/42"
        val strings = mutableMapOf("saved_uri_${member.path}" to uri, "dl_${member.path}" to uri)
        val sizes = mutableMapOf("saved_bytes_${member.path}" to 42L)
        fun recover(pending: Boolean = false) = MediaDownloader.verifiedOriginal(
            source, strings::get, { sizes[it] ?: -1L },
        ) { _, bytes -> resumeRow(pending, bytes, 42L) }
        assertNull(recover())
        strings["dl_$source"] = uri
        sizes["dl_complete_$source"] = 42L
        strings["source_$uri"] = member.downloadSource("body:2")
        assertNull(recover())
        strings["source_$uri"] = source
        assertNull(recover(pending = true))
        assertEquals(uri, recover())
        strings.remove("dl_$source")
        strings["saved_uri_$source"] = uri
        sizes["saved_bytes_$source"] = 43L
        assertNull(recover())
        sizes["saved_bytes_$source"] = 42L
        assertEquals(uri, recover())
    }

    @Test fun prepareRecollectsOriginalsInOrderAndNeverHandsOutAPartialBatch() {
        val queue = restart(prepare = true)
        val snapshot = checkNotNull(queue.restore(listOf(movie, member)) { true })
        assertTrue(snapshot.prepare)
        assertEquals(jobs, snapshot.jobs)
        val published = mutableMapOf(movie.downloadSource(camera) to "video")
        assertNull(queue.originals(published::get))
        published[member.downloadSource(camera)] = "photo"
        assertEquals(listOf("photo", "video"), queue.originals(published::get))
    }
}
