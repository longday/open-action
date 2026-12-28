package io.longday.openaction.ui.main

import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.TrimRange
import io.longday.openaction.net.DownloadFailure
import io.longday.openaction.net.DownloadFailureReason
import io.longday.openaction.net.MediaDownloader.Job
import io.longday.openaction.net.MediaDownloader.Result as DownloadResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryOriginalsTest {
    private val camera = CameraNetwork().apply { bound(begin()) }
    private val recovery = camera.downloads
    private val saved = GalleryOriginals()
    private val lead = CameraFile("burst_001.JPG", "")
    private val frame = lead.copy(path = "burst_002.JPG")
    private val video = CameraFile("clip.MP4", "")
    private val cut = Job(video, TrimRange(0, 1000))

    private fun retire(run: DownloadRecovery.Run): Set<String> {
        val done = recovery.finish(run)
        saved.record(run)
        return done
    }
    private fun failure(reason: DownloadFailureReason) = DownloadResult.Failed(DownloadFailure(reason, ""))

    @Test fun onlyFreshOriginalMarksTheActualMemberAcrossSelectionAndMetadataChanges() {
        val existing = CameraFile("existing.JPG", "")
        val failed = CameraFile("failed.JPG", "")
        val pending = CameraFile("pending.JPG", "")
        val run = checkNotNull(recovery.start(mapOf(
            lead.path to Job(frame), existing.path to Job(existing), video.path to cut,
            failed.path to Job(failed), pending.path to Job(pending),
        )))
        run.record(lead.path, DownloadResult.Original)
        run.record(existing.path, DownloadResult.Existing)
        run.record(video.path, DownloadResult.Trimmed)
        run.record(failed.path, failure(DownloadFailureReason.STORAGE_FULL))
        assertFalse(frame in saved)
        retire(run)
        assertTrue(frame.copy(starred = true, thumbPath = "new") in saved)
        assertFalse(frame.copy(storage = 1) in saved)
        assertFalse(lead in saved)
        assertFalse(existing in saved)
        assertFalse(video in saved)
        assertFalse(failed in saved)
        assertFalse(pending in saved)

        val next = checkNotNull(recovery.start(mapOf(lead.path to Job(lead))))
        next.record(lead.path, DownloadResult.Existing)
        retire(next)
        assertTrue(frame in saved)
        assertFalse(lead in saved)
    }

    @Test fun deselectingOrReplacingABurstAfterPublicationKeepsOnlyTheSavedFrameMarked() {
        for (selection in listOf(emptyMap(), mapOf(lead.path to Job(lead)))) {
            val run = checkNotNull(recovery.start(mapOf(lead.path to Job(frame))))
            run.record(lead.path, DownloadResult.Original)
            recovery.retainSelection(selection)
            assertTrue(retire(run).isEmpty())
            assertTrue(frame in saved)
            assertFalse(lead in saved)
            saved.clear()
        }
    }

    @Test fun cancellationKeepsEarlierSuccessButNotCancelledOutputs() {
        val run = checkNotNull(recovery.start(mapOf(lead.path to Job(frame), video.path to Job(video))))
        run.record(lead.path, DownloadResult.Original)
        recovery.cancel()
        run.record(video.path, failure(DownloadFailureReason.CANCELLED))
        retire(run)
        assertTrue(frame in saved)
        assertFalse(video in saved)
    }

    @Test fun cancellationBetweenPublicationAndCallbackStillMarksTheNewOriginal() {
        val run = checkNotNull(recovery.start(mapOf(video.path to Job(video))))
        recovery.cancel()
        run.record(video.path, DownloadResult.Original)
        retire(run)
        assertTrue(video in saved)
    }

    @Test fun prepareMarksFullOriginalInsteadOfQueuedCutAndDistinguishesIndexedSegments() {
        val indexed = video.copy(fileIndex = 12, segSubIndex = 1)
        val run = checkNotNull(recovery.start(mapOf(video.path to cut.copy(file = indexed)), prepare = true))
        run.record(video.path, DownloadResult.Original)
        retire(run)
        assertTrue(indexed in saved)
        assertFalse(indexed.copy(fileIndex = 13) in saved)
        assertFalse(indexed.copy(segSubIndex = 2) in saved)
    }

    @Test fun rejoinAccumulatesSuccessesButNewSessionStartsEmpty() {
        val jobs = mapOf(lead.path to Job(frame), video.path to Job(video))
        val first = checkNotNull(recovery.start(jobs))
        first.record(lead.path, DownloadResult.Original)
        first.record(video.path, failure(DownloadFailureReason.CONNECTION_LOST))
        val replacement = checkNotNull(camera.lost(first.request))
        retire(first)
        assertTrue(frame in saved)
        assertFalse(video in saved)
        camera.bound(replacement)
        val retry = checkNotNull(recovery.resume(jobs))
        retry.record(video.path, DownloadResult.Original)
        retire(retry)
        assertTrue(frame in saved)
        assertTrue(video in saved)

        camera.close()
        saved.clear()
        assertFalse(frame in saved)
        assertFalse(video in saved)
    }
}
