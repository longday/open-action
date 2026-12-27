package io.longday.openaction.net

import io.longday.openaction.net.HttpClient.Fetch.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class HttpClientDownloadTest {
    @get:Rule val temp = TemporaryFolder()
    private val out = ByteArrayOutputStream()
    private val logs = mutableListOf<String>()

    // AGP does not expose jdk.httpserver. A one-shot socket also allows a deliberate short body.
    private fun download(
        status: Int = 200,
        offset: Long = 0,
        body: String = "abcdef",
        length: Int? = body.length,
        range: String? = null,
        headLength: Int? = null,
        headStatus: Int = 200,
        sink: OutputStream = out,
        transfer: ((HttpClient) -> HttpClient.FetchResult)? = null,
        progress: (Long) -> Unit = {},
    ): HttpClient.FetchResult = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
        val client = HttpClient("127.0.0.1:${server.localPort}") { logs.add(it) }
        if (status == 0) {
            server.close()
            return client.downloadDetailed("/", sink, offset, progress)
        }
        val response = FutureTask {
            server.soTimeout = 3000
            server.accept().use { socket ->
                socket.soTimeout = 3000
                val input = socket.getInputStream().bufferedReader()
                val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                val statusLine = if (status == -1) "not an HTTP response" else "HTTP/1.1 $status Test"
                val size = length?.let { "Content-Length: $it\r\n" }.orEmpty()
                val bounds = range?.let { "Content-Range: $it\r\n" }.orEmpty()
                val reply = "$statusLine\r\n$size${bounds}Connection: close\r\n\r\n$body"
                socket.getOutputStream().write(reply.toByteArray())
                if (offset > 0) assertTrue("Range: bytes=$offset-" in headers)
            }
            if (headLength != null) server.accept().use { socket ->
                socket.soTimeout = 3000
                val input = socket.getInputStream().bufferedReader()
                assertTrue(input.readLine().startsWith("HEAD "))
                while (!input.readLine().isNullOrEmpty()) Unit
                val reply = "HTTP/1.1 $headStatus Test\r\nContent-Length: $headLength\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().write(reply.toByteArray())
            }
        }
        thread(isDaemon = true) { response.run() }
        val result = transfer?.invoke(client) ?: client.downloadDetailed("/", sink, offset, progress)
        response.get(4, TimeUnit.SECONDS)
        result
    }

    @Test fun jpegRangeAcceptsPartialOrBoundedOriginalButNotErrors() {
        fun fetch(status: Int, body: String, start: Long = 0): ByteArray? =
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val response = FutureTask {
                    server.soTimeout = 3000
                    server.accept().use { socket ->
                        socket.soTimeout = 3000
                        val input = socket.getInputStream().bufferedReader()
                        val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        val range = if (status == 206) "Content-Range: bytes 0-2/3\r\n" else ""
                        val reply = "HTTP/1.1 $status Test\r\nContent-Length: ${body.length}\r\n" +
                            "${range}Connection: close\r\n\r\n$body"
                        socket.getOutputStream().write(reply.toByteArray())
                        assertTrue("Range: bytes=$start-3" in headers)
                    }
                }
                thread(isDaemon = true) { response.run() }
                val result = HttpClient("127.0.0.1:${server.localPort}").getRange("/", start, 3)
                response.get(4, TimeUnit.SECONDS)
                result
            }
        assertArrayEquals("abc".toByteArray(), fetch(206, "abc"))
        assertArrayEquals("abcd".toByteArray(), fetch(200, "abcdef"))
        assertNull(fetch(200, "abcdef", start = 1))
        assertNull(fetch(404, "not found"))
    }

    @Test fun cancelAfterFirstChunkDoesNotWaitForRemainingBody() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 3000
            val client = HttpClient("127.0.0.1:${server.localPort}").forDownload()
            // The JDK serializes disconnect behind a blocking read, unlike Android. Control
            // the cancellation point here; the Android socket test covers an in-flight read.
            val worker = FutureTask { client.downloadDetailed("/", out, 0) { client.cancelDownload() } }
            thread(isDaemon = true) { worker.run() }
            server.accept().use { socket ->
                socket.soTimeout = 3000
                val request = socket.getInputStream().bufferedReader()
                assertTrue(request.readLine().startsWith("GET "))
                while (!request.readLine().isNullOrEmpty()) Unit
                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\nConnection: close\r\n\r\nabc".toByteArray())
                val result = worker.get(3, TimeUnit.SECONDS)
                assertEquals(INTERRUPTED, result.fetch)
                assertTrue(result.cause is InterruptedException)
                assertEquals("abc", out.toString())
            }
        }
    }

    @Test fun wholeBodyAndIgnoredRange() {
        assertEquals(DONE, download().fetch)
        assertEquals("abcdef", out.toString())
        assertEquals(RANGE_IGNORED, download(offset = 6).fetch)
        assertEquals("abcdef", out.toString())
    }

    @Test fun rangeProgressIncludesExistingBytes() {
        val totals = mutableListOf<Long>()
        val result = download(206, offset = 3, body = "def", range = "bytes 3-5/6") { totals.add(it) }
        assertEquals(DONE, result.fetch)
        assertEquals("def", out.toString())
        assertTrue(totals.first() > 3)
        assertEquals(6L, totals.last())
    }

    @Test fun intermediateRangeIsResumableButNotComplete() {
        assertEquals(INTERRUPTED, download(206, 6, "ghi", range = "bytes 6-8/12").fetch)
        assertEquals("ghi", out.toString())
        assertEquals(DONE, download(206, 9, "jkl", range = "bytes 9-11/12").fetch)
        assertEquals("ghijkl", out.toString())
    }

    @Test fun twoInterruptionsAndConflictingRangesPublishOnlyOneExactCopy() {
        val file = temp.newFile()
        var expected = -1L
        var completed = -1L
        val published = mutableListOf<String>()
        fun attempt(offset: Long, body: String, length: Int, range: String? = null): HttpClient.Fetch {
            val result = download(if (range == null) 200 else 206, offset, body, length, range, transfer = { client ->
                val pending = PendingDownload(expected, completed, { expected = it }, { completed = it })
                val outcome = RandomAccessFile(file, "rw").use { item ->
                    FileOutputStream(item.fd).use { pending.transfer(it, client, "/") {} }
                }
                pending.publishIfComplete { published.add(file.readText()) }
                outcome
            })
            return result.fetch
        }

        assertEquals(INTERRUPTED, attempt(0, "a", 12))
        assertEquals(INTERRUPTED, attempt(1, "bcdefgh", 11, "bytes 1-11/12"))
        assertEquals("abcdefgh", file.readText())
        assertEquals(INTERRUPTED, attempt(8, "XXXX", 4, "bytes 7-10/12"))
        assertEquals("abcdefgh", file.readText())
        assertTrue(published.isEmpty())
        assertEquals(-1L, completed)
        assertEquals(DONE, attempt(8, "ijkl", 4, "bytes 8-11/12"))
        assertEquals(listOf("abcdefghijkl"), published)
    }

    @Test fun changedTotalOrIgnoredRangeRestartsFromZeroWithoutSplicing() {
        for (range in listOf(null, "bytes 0-5/6", "bytes 3-5/6")) {
            val file = temp.newFile().apply { writeText("old") }
            var expected = 12L
            val published = mutableListOf<String>()
            fun attempt(offset: Long, bounds: String?): HttpClient.Fetch {
                val pending = PendingDownload(expected, -1, { expected = it }, {})
                val body = if (bounds == "bytes 3-5/6") "def" else "abcdef"
                val result = download(if (bounds == null) 200 else 206, offset, body, range = bounds,
                    transfer = { client ->
                        RandomAccessFile(file, "rw").use { item ->
                            FileOutputStream(item.fd).use { pending.transfer(it, client, "/") {} }
                        }
                    })
                pending.publishIfComplete { published.add(file.readText()) }
                return result.fetch
            }
            assertEquals(RANGE_IGNORED, attempt(3, range))
            assertEquals(0L, file.length())
            assertEquals(-1L, expected)
            assertTrue(published.isEmpty())
            assertEquals(DONE, attempt(0, null))
            assertEquals(listOf("abcdef"), published)
        }
    }

    @Test fun overlongRangeRollsBackEvenWhenTheFirstBufferFit() {
        val file = temp.newFile().apply { writeText("abc") }
        val pending = PendingDownload(65539, -1, {}, { fail("Incomplete file marked complete") })
        val result = download(206, 3, "x".repeat(65537), length = null, range = "bytes 3-65538/65539",
            transfer = { client ->
                RandomAccessFile(file, "rw").use { item ->
                    FileOutputStream(item.fd).use { pending.transfer(it, client, "/") {} }
                }
            })
        assertEquals(INTERRUPTED, result.fetch)
        assertEquals("abc", file.readText())
        assertFalse(pending.publishIfComplete { fail("Corrupt response published") })
    }

    @Test fun completeHttpBodyCannotPublishAShortStoredFile() {
        val file = temp.newFile()
        val pending = PendingDownload(-1, -1, {}, { fail("Short file marked complete") })
        assertThrows(IOException::class.java) {
            download(transfer = { client ->
                FileOutputStream(file).use { stream ->
                    pending.transfer(stream, client, "/") { bytes ->
                        if (bytes == 6L) stream.channel.truncate(4)
                    }
                }
            })
        }
        assertFalse(pending.publishIfComplete { fail("Short file published") })
    }

    @Test fun failedPublicationRetriesWithoutFetchingOrPublishingTwice() {
        val file = temp.newFile()
        var completed = -1L
        val first = PendingDownload(-1, -1, {}, { completed = it })
        download(transfer = { client ->
            FileOutputStream(file).use { first.transfer(it, client, "/") {} }
        })
        assertThrows(IOException::class.java) { first.publishIfComplete { throw IOException("Update failed") } }
        val retry = PendingDownload(6, completed, {}, { fail("Already downloaded") })
        RandomAccessFile(file, "rw").use { item ->
            FileOutputStream(item.fd).use {
                assertEquals(DONE, retry.transfer(it, HttpClient("127.0.0.1:0"), "/") {}.fetch)
            }
        }
        val published = mutableListOf<String>()
        repeat(2) { retry.publishIfComplete { published.add(file.readText()) } }
        assertEquals(listOf("abcdef"), published)
    }

    @Test fun invalidRangeCannotPollutePendingFile() {
        for (range in listOf(null, "bytes 0-2/6", "bytes 3-5/*", "bytes 3-6/6", "bytes 3-4/6", "bytes 0-5/6")) {
            assertEquals(INTERRUPTED, download(206, 3, "def", range = range).fetch)
            assertEquals(0, out.size())
        }
    }

    @Test fun partialResponseWithWholeBodyStatusCannotPublish() {
        assertEquals(INTERRUPTED, download(200, body = "abc", range = "bytes 0-2/6").fetch)
        assertEquals(0, out.size())
    }

    @Test fun closeDelimitedBodyNeedsIndependentLength() {
        assertEquals(INTERRUPTED, download(length = null, headLength = 12).fetch)
        assertEquals(DONE, download(length = null, headLength = 6).fetch)
        assertEquals(INTERRUPTED, download(length = null, headLength = 6, headStatus = 206).fetch)
    }

    @Test fun resumeAtEofRequiresAnIndependentFullLength() {
        assertEquals(DONE, download(416, offset = 6, headLength = 6).fetch)
        assertEquals(RANGE_IGNORED, download(416, offset = 6, headLength = 5).fetch)
        assertEquals(FAILED, download(416, offset = 6, headLength = 12).fetch)
        assertEquals(FAILED, download(416, offset = 6, headLength = 6, headStatus = 206).fetch)
        assertEquals(RANGE_IGNORED, download(206, offset = 3, range = "bytes 0-5/6").fetch)
        assertEquals(0, out.size())
    }

    @Test fun refusalsPreserveStatusAndDoNotWriteErrorBodies() {
        for (status in listOf(500, 404)) {
            val result = download(status)
            assertEquals(FAILED, result.fetch)
            assertEquals(status, result.httpStatus)
            assertEquals(0, out.size())
        }
    }

    @Test fun shortBodyLeavesBytesToResume() {
        val result = download(length = 12)
        assertEquals(INTERRUPTED, result.fetch)
        assertFalse(result.sinkFailed)
        assertTrue(result.cause is IOException)
        assertEquals("abcdef", out.toString())
    }

    @Test fun invalidResponseIsNotARejection() {
        val result = download(status = -1)
        assertEquals(INTERRUPTED, result.fetch)
        assertTrue(result.cause is IOException)
        assertNull(result.httpStatus)
        assertEquals(0, out.size())
    }

    @Test fun writeAndFlushErrorsPreserveTheLocalCause() {
        val error = IOException("No space left on device")
        for (sink in listOf(object : OutputStream() {
            override fun write(b: Int) = throw error
        }, object : ByteArrayOutputStream() {
            override fun flush() = throw error
        })) {
            val result = download(sink = sink)
            assertEquals(INTERRUPTED, result.fetch)
            assertTrue(result.sinkFailed)
            assertSame(error, result.cause)
            assertFalse(logs.any { it.contains("No space left on device") })
        }
    }

    @Test fun refusedConnectionIsResumable() {
        val result = download(status = 0)
        assertFalse(logs.any { it.contains("127.0.0.1") })
        assertEquals(INTERRUPTED, result.fetch)
        assertTrue(result.cause is IOException)
        assertFalse(result.sinkFailed)
    }
}
