package io.longday.openaction.ui.main

import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.TrimRange
import io.longday.openaction.net.DownloadFailureReason.*
import io.longday.openaction.net.MediaDownloader.Job
import org.junit.Assert.*
import org.junit.Test

class DownloadRecoveryTest {
    private val clip = Job(CameraFile("video.mp4", ""))
    private val queue = mapOf("video" to clip)
    private val link = CameraNetwork().apply { bound(begin()) }
    private val recovery = DownloadRecovery(link)

    private fun pause(run: DownloadRecovery.Run) {
        run.record("video", false, CONNECTION_LOST)
        recovery.finish(run)
    }

    @Test fun cameraDisconnectPreservesQueueAcrossEitherLossAndWorkerOrdering() {
        for (wifiFirst in listOf(false, true)) for (workerFirst in listOf(false, true)) {
            val camera = CameraNetwork().apply { bound(begin()) }
            val jobs = camera.downloads
            val run = checkNotNull(jobs.start(queue))
            val old = if (wifiFirst) checkNotNull(camera.lost(run.request)) else run.request
            if (workerFirst) {
                run.record("video", false, CONNECTION_LOST)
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
                run.record("video", false, CONNECTION_LOST)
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
        first.record("photo", true, null)
        pause(first)

        val retry = checkNotNull(recovery.resume(mapOf("video" to segment), timer = first))
        assertEquals(listOf(clip), retry.transferJobs())
        assertEquals(listOf("video", "photo"), retry.originals?.keys?.toList())
        retry.record("video", true, null)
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
        run.record("video", true, null)
        assertTrue(recovery.finish(run).isEmpty())
        assertFalse(checkNotNull(run.originals).containsKey("video"))
    }

    @Test fun manualRetryAfterHttpStallDoesNotIncludeOtherFailuresOrNewSelections() {
        val selected = queue + listOf("storage", "permission", "done", "burst", "trim").associateWith {
            Job(CameraFile(it, ""))
        } + ("segment" to clip.copy(trim = TrimRange(1000, 3000)))
        val run = checkNotNull(recovery.start(selected))
        run.record("storage", false, STORAGE_FULL)
        run.record("permission", false, PERMISSION_DENIED)
        run.record("done", true, null)
        run.record("burst", false, CONNECTION_LOST)
        run.record("trim", false, CONNECTION_LOST)
        run.record("segment", false, CONNECTION_LOST)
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
            run.record("saved", true, null)
            if (cancelFirst) recovery.cancel()
            run.record("video", false, CONNECTION_LOST)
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
        run.record("video", false, CONNECTION_LOST)
        run.record("other", false, CANCELLED)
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
            run.record("video", false, CONNECTION_LOST)
            if (exitFirst) recovery.finish(run) else link.bound(request)
            assertNull(recovery.resume(queue))
            if (exitFirst) link.bound(request) else recovery.finish(run)
            run = checkNotNull(recovery.resume(queue))
            assertEquals(queue, run.jobs)
            assertNull(recovery.resume(queue))
            assertNull(recovery.start(queue))
        }
        run.record("video", true, null)
        assertEquals(setOf("video"), recovery.finish(run))
        assertNull(recovery.resume(queue))
    }
}
