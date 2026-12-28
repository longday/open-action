package io.longday.openaction.ui.main

import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.TrimRange
import io.longday.openaction.net.DownloadFailureReason.*
import io.longday.openaction.net.MediaDownloader.Job
import io.longday.openaction.net.MediaDownloader.Result as DownloadResult
import io.longday.openaction.net.DownloadFailure
import org.junit.Assert.*
import org.junit.Test

class DownloadRecoveryTest {
    private val clip = Job(CameraFile("video.mp4", ""))
    private val queue = mapOf("video" to clip)
    private val link = CameraNetwork().apply { bound(begin()) }
    private val recovery = DownloadRecovery(link)

    private fun failure(reason: io.longday.openaction.net.DownloadFailureReason) =
        DownloadResult.Failed(DownloadFailure(reason, ""))

    @Test fun onlyNewOriginalReportsTheActualBurstFrameAndLateCallbacksCannotClaimTheNextRun() {
        val frame = Job(CameraFile("frame-2.jpg", ""))
        val selected = mapOf("lead" to frame, "local" to clip, "cut" to clip.copy(trim = TrimRange(0, 1000)), "late" to clip)
        val first = checkNotNull(recovery.start(selected))
        assertNull(recovery.start(selected))
        first.record("lead", DownloadResult.Original)
        first.record("local", DownloadResult.Existing)
        first.record("cut", DownloadResult.Trimmed)
        recovery.cancel()
        first.record("late", DownloadResult.Original)
        assertEquals(setOf("lead", "local", "cut", "late"), recovery.finish(first))
        val originals = first.completed.filterValues { it == DownloadResult.Original }.keys
        assertEquals(listOf("frame-2.jpg", "video.mp4"), originals.map { first.jobs.getValue(it).file.path })
        val next = checkNotNull(recovery.start(queue))
        assertTrue(recovery.finish(first).isEmpty())
        assertNull(recovery.start(queue))
        pause(next)
        assertNull(recovery.start(queue))
        assertEquals(queue, recovery.resume(queue, timer = next)?.jobs)
    }

    private fun pause(run: DownloadRecovery.Run) {
        run.record("video", failure(CONNECTION_LOST))
        recovery.finish(run)
    }

    @Test fun cameraDisconnectPreservesQueueAcrossEitherLossAndWorkerOrdering() {
        for (wifiFirst in listOf(false, true)) for (workerFirst in listOf(false, true)) {
            val camera = CameraNetwork().apply { bound(begin()) }
            val jobs = camera.downloads
            val run = checkNotNull(jobs.start(queue))
            val old = if (wifiFirst) checkNotNull(camera.lost(run.request)) else run.request
            if (workerFirst) {
                run.record("video", failure(CONNECTION_LOST))
                jobs.finish(run)
            }
            val next = checkNotNull(camera.bleLost())
            assertFalse(camera.connected)
            assertFalse(camera.bound(old))
            assertNull(camera.lost(old))
            assertNull(jobs.resume(queue))
            assertFalse(camera.radioReady(next, true))
            assertTrue(camera.bleRestored(next))
            assertFalse(camera.bleRestored(next))
            assertTrue(camera.radioReady(next, true))
            assertTrue(camera.bound(next))
            if (!workerFirst) {
                assertNull(jobs.resume(queue))
                run.record("video", failure(CONNECTION_LOST))
                jobs.finish(run)
            }
            assertEquals(queue, jobs.resume(queue)?.jobs)
            assertNull(jobs.resume(queue))
        }
    }

    @Test fun bleRecoveryRequiresATransferAndStopsOnTeardownOrExhaustion() {
        assertNull(link.bleLost())
        checkNotNull(link.downloads.start(queue))
        repeat(3) { checkNotNull(link.bleLost()) }
        assertNull(link.bleLost())
        val camera = CameraNetwork().apply { bound(begin()) }
        checkNotNull(camera.downloads.start(queue))
        val stale = checkNotNull(camera.bleLost())
        camera.close()
        assertNull(camera.bleLost())
        assertFalse(camera.bleRestored(stale))
        assertFalse(camera.radioReady(stale, true))
    }

    @Test fun lateLossSupersedesHttpRetryEvenAfterTransportExhaustion() {
        val first = checkNotNull(recovery.start(queue))
        pause(first)
        assertNull(recovery.resume(queue))
        val next = checkNotNull(link.lost(first.request))
        assertNull(recovery.resume(queue, timer = first))
        link.bound(next)
        val second = checkNotNull(recovery.resume(queue))
        pause(second)
        assertNull(recovery.resume(queue, timer = first))
        val http = checkNotNull(recovery.resume(queue, timer = second))
        assertEquals(CameraNetwork.Status.CONNECTED, link.status)
        pause(http)
        assertNull(recovery.resume(queue, timer = http))
        assertTrue(recovery.needsRetry)
        link.bound(checkNotNull(link.lost(http.request)))
        assertEquals(queue, recovery.resume(queue)?.jobs)
    }

    @Test fun prepareDownloadsWholeOriginalsAcrossRetriesWithoutChangingOrdinaryTrims() {
        val segment = clip.copy(trim = TrimRange(1000, 3000))
        val selected = mapOf("video" to segment, "photo" to Job(CameraFile("photo.jpg", "")))
        val first = checkNotNull(recovery.start(selected, prepare = true))
        assertEquals(listOf(clip, selected.getValue("photo")), first.transferJobs())
        first.record("photo", DownloadResult.Original)
        pause(first)

        val retry = checkNotNull(recovery.resume(mapOf("video" to segment), timer = first))
        assertEquals(listOf(clip), retry.transferJobs())
        assertEquals(listOf("video", "photo"), retry.originals?.keys?.toList())
        retry.record("video", DownloadResult.Original)
        recovery.finish(retry)

        val download = checkNotNull(recovery.start(selected))
        assertEquals(segment, download.transferJobs().first())
        assertNull(download.originals)
        pause(download)
        assertFalse(recovery.resumePending)
    }

    @Test fun changingTheQueuedTrimDuringPreparationDoesNotDequeueTheReplacement() {
        val run = checkNotNull(recovery.start(queue, prepare = true))
        recovery.retainSelection(mapOf("video" to clip.copy(trim = TrimRange(1000, 3000))))
        run.record("video", DownloadResult.Original)
        assertTrue(recovery.finish(run).isEmpty())
        assertFalse(checkNotNull(run.originals).containsKey("video"))
    }

    @Test fun manualRetryAfterHttpStallDoesNotIncludeOtherFailuresOrNewSelections() {
        val selected = queue + listOf("storage", "permission", "done", "burst", "trim").associateWith {
            Job(CameraFile(it, ""))
        } + ("segment" to clip.copy(trim = TrimRange(1000, 3000)))
        val run = checkNotNull(recovery.start(selected))
        run.record("storage", failure(STORAGE_FULL))
        run.record("permission", failure(PERMISSION_DENIED))
        run.record("done", DownloadResult.Original)
        run.record("burst", failure(CONNECTION_LOST))
        run.record("trim", failure(CONNECTION_LOST))
        run.record("segment", failure(CONNECTION_LOST))
        pause(run)
        val edited = selected + mapOf("burst" to clip, "trim" to clip.copy(trim = TrimRange(0, 10)), "extra" to clip)
        val next = checkNotNull(recovery.resume(edited, timer = run))
        assertEquals(queue, next.jobs)
        pause(next)
        assertTrue(recovery.needsRetry)
        assertEquals(queue, recovery.resume(edited, manual = true)?.jobs)
    }

    @Test fun userCancellationWinsBeforeOrAfterNetworkFailureAndKeepsCompletedItems() {
        for (cancelFirst in listOf(true, false)) {
            val run = checkNotNull(recovery.start(queue + ("saved" to clip)))
            run.record("saved", DownloadResult.Original)
            if (cancelFirst) recovery.cancel()
            run.record("video", failure(CONNECTION_LOST))
            if (!cancelFirst) recovery.cancel()
            assertEquals(setOf("saved"), recovery.finish(run))
            assertFalse(recovery.resumePending)
            link.bound(checkNotNull(link.lost(run.request)))
            assertNull(recovery.resume(queue))
        }
    }

    @Test fun cancellingPendingTransportRetryDoesNotBlockManualDownload() {
        val run = checkNotNull(recovery.start(queue))
        pause(run)
        recovery.cancel()
        assertNull(recovery.resume(queue, timer = run))
        assertEquals(queue, recovery.start(queue)?.jobs)
    }

    @Test fun cancellationOrSessionEndInvalidatesQueuedRecovery() {
        val run = checkNotNull(recovery.start(queue + ("other" to clip)))
        run.record("video", failure(CONNECTION_LOST))
        run.record("other", failure(CANCELLED))
        recovery.finish(run)
        link.bound(checkNotNull(link.lost(run.request)))
        assertNull(recovery.resume(queue))
        val replacement = checkNotNull(recovery.start(queue))
        pause(replacement)
        link.close()
        assertNull(recovery.resume(queue, timer = replacement))
        assertNull(recovery.resume(queue, manual = true))
    }

    @Test fun removingASelectionWhileOfflineCancelsThatRetry() {
        val run = checkNotNull(recovery.start(queue))
        val next = checkNotNull(link.lost(run.request))
        recovery.retainSelection(emptyMap())
        pause(run)
        link.bound(next)
        assertNull(recovery.resume(queue))
    }

    @Test fun twoInterruptionsResumeOnceInEitherWorkerExitOrder() {
        var run = checkNotNull(recovery.start(queue))
        for (exitFirst in listOf(false, true)) {
            val request = checkNotNull(link.lost(checkNotNull(link.request)))
            run.record("video", failure(CONNECTION_LOST))
            if (exitFirst) recovery.finish(run) else link.bound(request)
            assertNull(recovery.resume(queue))
            if (exitFirst) link.bound(request) else recovery.finish(run)
            run = checkNotNull(recovery.resume(queue))
            assertEquals(queue, run.jobs)
            assertNull(recovery.resume(queue))
            assertNull(recovery.start(queue))
        }
        run.record("video", DownloadResult.Original)
        assertEquals(setOf("video"), recovery.finish(run))
        assertNull(recovery.resume(queue))
    }
}
