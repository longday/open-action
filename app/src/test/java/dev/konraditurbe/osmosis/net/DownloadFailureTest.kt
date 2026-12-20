package dev.konraditurbe.osmosis.net

import dev.konraditurbe.osmosis.net.DownloadFailureReason.*
import dev.konraditurbe.osmosis.net.FailureStage.*
import org.junit.Assert.*
import org.junit.Test
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.CancellationException

class DownloadFailureTest {
    @Test fun nestedLocalErrorsOverrideStageAndStatus() {
        for (signal in listOf("ENOSPC", "No space left on device", "EDQUOT", "Disk quota exceeded")) {
            val error = IOException("write failed", RuntimeException("wrapped", IOException(signal)))
            assertEquals(STORAGE_FULL, classifyDownloadFailure(SINK_WRITE, error))
            assertEquals(STORAGE_FULL, classifyDownloadFailure(FETCH, error, 500))
        }
        for (signal in listOf("EACCES", "EPERM", "Permission denied")) {
            assertEquals(PERMISSION_DENIED, classifyDownloadFailure(GALLERY, FileNotFoundException(signal)))
        }
        assertEquals(PERMISSION_DENIED, classifyDownloadFailure(OTHER, IOException("ENOSPC", SecurityException())))
    }

    @Test fun cameraRefusalsDistinguishBusyFromUnsupported() {
        for (status in listOf(404, 500, 503)) assertEquals(CAMERA_BUSY, classifyDownloadFailure(FETCH, null, status))
        for (status in listOf(400, 403)) assertEquals(UNSUPPORTED, classifyDownloadFailure(FETCH, null, status))
    }

    @Test fun networkTimeoutIsNotCancellation() {
        for (e in listOf(SocketException(), SocketTimeoutException(), EOFException(), IOException("unexpected end of stream"))) {
            assertEquals(CONNECTION_LOST, classifyDownloadFailure(FETCH, e))
        }
        for (e in listOf(InterruptedException(), CancellationException(), ClosedByInterruptException())) {
            assertEquals(CANCELLED, classifyDownloadFailure(FETCH, SecurityException(e)))
        }
    }

    @Test fun nativeTrimIoNeedsReachability() {
        assertEquals(UNSUPPORTED, classifyDownloadFailure(TRIM, IllegalStateException()))
        assertEquals(UNSUPPORTED, classifyDownloadFailure(TRIM, IllegalArgumentException()))
        assertEquals(CONNECTION_LOST, classifyDownloadFailure(TRIM, IOException(), cameraReachable = false))
        assertEquals(UNSUPPORTED, classifyDownloadFailure(TRIM, IOException(), cameraReachable = true))
        assertEquals(UNKNOWN, classifyDownloadFailure(TRIM, IOException()))
    }

    @Test fun trimProbesOnlyAmbiguousIoFailures() {
        var probes = 0
        fun reason(e: Exception) = classifyTrimFailure(e) { probes++; false }
        assertEquals(STORAGE_FULL, reason(IOException("ENOSPC")))
        assertEquals(PERMISSION_DENIED, reason(IOException("EACCES")))
        assertEquals(CANCELLED, reason(ClosedByInterruptException()))
        assertEquals(UNSUPPORTED, reason(IllegalStateException()))
        assertEquals(0, probes)
        assertEquals(CONNECTION_LOST, reason(IOException()))
        assertEquals(1, probes)
    }

    @Test fun unattributedLocalFailuresAreNotNetworkProblems() {
        assertEquals(UNKNOWN, classifyDownloadFailure(SINK_WRITE, IOException("Input/output error")))
        assertEquals(UNKNOWN, classifyDownloadFailure(GALLERY, FileNotFoundException()))
        assertEquals(UNKNOWN, classifyDownloadFailure(OTHER, RuntimeException()))
    }

    @Test fun onlyHopelessRetriesStopImmediately() {
        assertEquals(setOf(STORAGE_FULL, PERMISSION_DENIED, UNSUPPORTED, CANCELLED),
            DownloadFailureReason.entries.filter { it.endsJobImmediately }.toSet())
    }

    @Test fun onlyConfirmedMissingRowsLoseTheirResumeKey() {
        assertTrue(shouldDropResumeKey(UNKNOWN, false))
        assertFalse(shouldDropResumeKey(UNKNOWN, null))
        assertFalse(shouldDropResumeKey(UNKNOWN, true))
        assertFalse(shouldDropResumeKey(PERMISSION_DENIED, false))
        assertFalse(shouldDropResumeKey(STORAGE_FULL, false))
    }
}
