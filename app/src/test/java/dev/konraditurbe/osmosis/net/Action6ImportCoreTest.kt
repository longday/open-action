package dev.konraditurbe.osmosis.net

import dev.konraditurbe.osmosis.net.Action6FailureReason.*
import dev.konraditurbe.osmosis.net.Action6FileOutcome.Status.*
import dev.konraditurbe.osmosis.net.HttpClient.Fetch
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.*
import org.junit.Test

class Action6ImportCoreTest {
    private val jpeg = byteArrayOf(-1, -40, 23, 45, -1, -39)

    @Test fun identitySeparatesCamerasAndStores() {
        val a = action6PhotoIdentity("ab:CD", 0, "DCIM/a.JPG")
        assertEquals(a, action6PhotoIdentity("AB:CD", 0, "DCIM/a.JPG"))
        assertNotEquals(a, action6PhotoIdentity("AB:CE", 0, "DCIM/a.JPG"))
        assertNotEquals(a, action6PhotoIdentity("AB:CD", 1, "DCIM/a.JPG"))
        assertNotEquals(a, action6PhotoIdentity("AB:CD", 0, "DCIM/b.JPG"))
    }

    @Test fun streamRetainsExactBytesAndAcceptsSplitMarkers() {
        val bytes = ByteArrayOutputStream()
        val checker = JpegOutput(SinkCapture(bytes))
        checker.write(jpeg[0].toInt())
        checker.write(jpeg, 1, 4)
        assertFalse(checker.complete)
        checker.write(jpeg[5].toInt())
        assertTrue(checker.complete)
        assertArrayEquals(jpeg, bytes.toByteArray())
        assertNull(classifyAction6Fetch(Fetch.DONE, null, checker.complete))
    }

    @Test fun zeroPaddedPhotoIsPreservedAcrossChunkBoundaries() {
        val body = jpeg + ByteArray(872)
        for (split in listOf(0, 1, jpeg.lastIndex, jpeg.size, jpeg.size + 1, body.size)) {
            val bytes = ByteArrayOutputStream()
            val checker = JpegOutput(bytes)
            checker.write(body, 0, split)
            checker.write(body, split, body.size - split)
            assertArrayEquals(body, bytes.toByteArray())
            assertNull(classifyAction6Fetch(Fetch.DONE, null, checker.complete))
            assertEquals(NETWORK, classifyAction6Fetch(Fetch.INTERRUPTED, null, checker.complete))
        }
    }

    @Test fun paddingCannotCompleteTruncatedImagesOrJoinSeparatedMarkerBytes() {
        val thumbnail = jpeg + byteArrayOf(23, 45)
        val separated = jpeg.copyOf(jpeg.size - 1) + byteArrayOf(0, -39)
        val empty = byteArrayOf(-1, -40, -1, -39)
        for (body in listOf(thumbnail, jpeg + byteArrayOf(0, 1), separated, empty)) {
            val checker = JpegOutput(ByteArrayOutputStream())
            for (b in body + ByteArray(4)) checker.write(b.toInt())
            assertFalse(checker.complete)
        }
        val checker = JpegOutput(ByteArrayOutputStream())
        checker.write(thumbnail)
        checker.write(byteArrayOf(-1, -39, 0))
        assertTrue(checker.complete)
    }

    @Test fun rejectsEmptyTruncatedAndNonJpegBodies() {
        for (body in listOf(byteArrayOf(), jpeg.copyOf(5), "<html>".toByteArray())) {
            val checker = JpegOutput(ByteArrayOutputStream()).apply { write(body) }
            assertFalse(checker.complete)
            assertEquals(UNSUPPORTED, classifyAction6Fetch(Fetch.DONE, null, checker.complete))
        }
    }

    @Test fun failuresNeedReasonsAndDuplicatesAreNotFailures() {
        val outcomes = listOf(
            Action6FileOutcome("a.JPG", SAVED),
            Action6FileOutcome("b.JPG", DUPLICATE),
            Action6FileOutcome("c.JPG", DUPLICATE),
            Action6FileOutcome("d.JPG", FAILED, NETWORK),
        )
        val result = Action6ImportResult(outcomes, interrupted = false)
        assertEquals(1, result.saved)
        assertEquals(2, result.duplicates)
        assertEquals(1, result.failed)
        assertThrows(IllegalArgumentException::class.java) { Action6FileOutcome("x.jpg", FAILED) }
        assertTrue(summarizeAction6Import(Action6ImportResult(outcomes.dropLast(1), false)).groups.isEmpty())
    }

    @Test fun permissionTakesPriorityAcrossTheCauseChain() {
        assertEquals(PERMISSION, classifyAction6Error(SecurityException()))
        assertEquals(PERMISSION, classifyAction6Error(IOException("ENOSPC", SecurityException())))
        assertEquals(STORAGE_FULL, classifyAction6Error(IOException(IOException("write failed: enospc"))))
        assertEquals(STORAGE_FULL, classifyAction6Error(IOException("No space left on device")))
        assertEquals(STORAGE, classifyAction6Error(IOException("broken pipe")))
        assertEquals(STORAGE, classifyAction6Error(IllegalStateException()))
    }

    @Test fun sinkPreservesFirstWriteFailureAcrossFlushAndClose() {
        val full = IOException("ENOSPC")
        val sink = SinkCapture(object : OutputStream() {
            override fun write(value: Int) = fail("Expected a bulk write")
            override fun write(data: ByteArray, offset: Int, count: Int) = throw full
            override fun flush() = throw IOException("flush")
            override fun close() = throw IOException("close")
        })
        assertSame(full, assertThrows(IOException::class.java) { JpegOutput(sink).write(jpeg) })
        assertThrows(IOException::class.java) { sink.flush() }
        assertThrows(IOException::class.java) { sink.close() }
        assertSame(full, sink.error)
        assertEquals(STORAGE_FULL, classifyAction6Fetch(Fetch.INTERRUPTED, sink.error, false))
    }

    @Test fun sinkCapturesFinalizationErrorsEvenAfterACompleteBody() {
        for (failOnFlush in listOf(true, false)) {
            val error = IOException("storage")
            val sink = SinkCapture(object : ByteArrayOutputStream() {
                override fun flush() { if (failOnFlush) throw error }
                override fun close() { if (!failOnFlush) throw error }
            })
            val checker = JpegOutput(sink).apply { write(jpeg) }
            assertThrows(IOException::class.java) { if (failOnFlush) sink.flush() else sink.close() }
            assertSame(error, sink.error)
            assertEquals(STORAGE, classifyAction6Fetch(Fetch.DONE, sink.error, checker.complete))
        }
    }

    @Test fun unsuccessfulFetchWithoutSinkErrorMeansNetwork() {
        for (fetch in listOf(Fetch.FAILED, Fetch.INTERRUPTED, Fetch.RANGE_IGNORED)) {
            assertEquals(NETWORK, classifyAction6Fetch(fetch, null, false))
        }
    }

    @Test fun summaryOrdersReasonsAndLimitsExamplesButNotCounts() {
        val network = (1..10).map { Action6FileOutcome("$it.JPG", FAILED, NETWORK) }
        val full = Action6FileOutcome("full.jpg", FAILED, STORAGE_FULL)
        for (outcomes in listOf(network + full, listOf(full) + network)) {
            val summary = summarizeAction6Import(Action6ImportResult(outcomes, false))
            assertEquals(11, summary.failed)
            assertEquals(listOf(STORAGE_FULL, NETWORK), summary.groups.map { it.reason })
            assertEquals(10, summary.groups.last().count)
            assertEquals(listOf("1.JPG", "2.JPG", "3.JPG"), summary.groups.last().examples)
        }
    }

    @Test fun logNamesFileReasonAndErrorOnlyForFailures() {
        val failure = Action6FileOutcome("a.JPG", FAILED, STORAGE_FULL, "IOException")
        assertEquals("a.JPG: reason=STORAGE_FULL error=IOException", action6OutcomeLogLine(failure))
        assertEquals("b.JPG: duplicate", action6OutcomeLogLine(Action6FileOutcome("b.JPG", DUPLICATE)))
    }
}
