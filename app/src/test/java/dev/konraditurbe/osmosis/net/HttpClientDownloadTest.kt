package dev.konraditurbe.osmosis.net

import dev.konraditurbe.osmosis.net.HttpClient.Fetch.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class HttpClientDownloadTest {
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
        val result = client.downloadDetailed("/", sink, offset, progress)
        response.get(4, TimeUnit.SECONDS)
        result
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

    @Test fun invalidRangeCannotPollutePendingFile() {
        for (range in listOf(null, "bytes 0-2/6", "bytes 3-5/*", "bytes 3-6/6", "bytes 3-4/6")) {
            assertEquals(INTERRUPTED, download(206, 3, "def", range = range).fetch)
            assertEquals(0, out.size())
        }
    }

    @Test fun closeDelimitedBodyNeedsIndependentLength() {
        assertEquals(INTERRUPTED, download(length = null, headLength = 12).fetch)
        assertEquals(DONE, download(length = null, headLength = 6).fetch)
        assertEquals(INTERRUPTED, download(length = null, headLength = 6, headStatus = 206).fetch)
    }

    @Test fun resumeAtEofRequiresAnIndependentFullLength() {
        assertEquals(DONE, download(416, offset = 6, headLength = 6).fetch)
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
