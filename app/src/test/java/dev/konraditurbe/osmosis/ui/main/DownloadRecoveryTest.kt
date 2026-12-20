package dev.konraditurbe.osmosis.ui.main

import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.core.TrimRange
import dev.konraditurbe.osmosis.net.DownloadFailureReason.*
import dev.konraditurbe.osmosis.net.MediaDownloader.Job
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
