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
        length: Int = body.length,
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
                val reply = "$statusLine\r\nContent-Length: $length\r\nConnection: close\r\n\r\n$body"
                socket.getOutputStream().write(reply.toByteArray())
                if (offset > 0) assertTrue("Range: bytes=$offset-" in headers)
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
        val result = download(206, offset = 3, body = "def") { totals.add(it) }
        assertEquals(DONE, result.fetch)
        assertEquals("def", out.toString())
        assertTrue(totals.first() > 3)
        assertEquals(6L, totals.last())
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
