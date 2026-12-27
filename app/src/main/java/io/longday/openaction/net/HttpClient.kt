package io.longday.openaction.net

import java.io.EOFException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Thin client for the camera's lighttpd /v2 file API. Process must be bound to the camera net. */
class HttpClient(
    private val ip: String = "192.168.2.1",
    private val log: (String) -> Unit = {},
) {
    // Only the serial download worker owns this copy; thumbnails and previews share the original.
    internal fun forDownload() = HttpClient(ip, log).also { it.trackDownload = true }
    private var trackDownload = false
    @Volatile private var cancelled = false
    @Volatile private var active: HttpURLConnection? = null

    internal fun cancelDownload() {
        cancelled = true
        val connection = active ?: return
        // disconnect() can wait on a platform socket lock; never run it on the UI thread.
        Thread { connection.disconnect() }.start()
    }

    private fun beginRequest(connection: HttpURLConnection) {
        if (!trackDownload) return
        active = connection
        if (cancelled) throw InterruptedException()
    }

    private fun endRequest(connection: HttpURLConnection) {
        if (trackDownload) active = null
        connection.disconnect()
    }

    /** Absolute URL for a camera path, e.g. for MediaExtractor/MediaPlayer data sources. */
    fun url(path: String): String = "http://$ip$path"

    private fun open(path: String, method: String, rangeStart: Long = -1): HttpURLConnection =
        (URL("http://$ip$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 20_000
            requestMethod = method
            setRequestProperty("Accept", "*/*")
            if (rangeStart > 0) setRequestProperty("Range", "bytes=$rangeStart-")
        }

    /**
     * HTTP status code for a HEAD, or -1 on error.
     *
     * Note that on a drone **-1 is the normal answer for a file that isn't there**: that firmware
     * reports a missing file by closing the connection rather than sending a 404, so the request throws
     * instead of returning a status. Callers must not read -1 as "network problem".
     */
    fun headCode(path: String): Int {
        val c = open(path, "HEAD")
        return try {
            beginRequest(c)
            c.responseCode
        } catch (e: Exception) {
            log("HEAD $path ERR ${e.javaClass.simpleName}: ${e.message}"); -1
        } finally {
            endRequest(c)
        }
    }

    /** Content-Length of a file, or -1 if missing/not found. */
    fun head(path: String): Long {
        val c = open(path, "HEAD")
        return try {
            beginRequest(c)
            if (c.responseCode == 200) c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1
            else -1
        } catch (_: Exception) {
            -1
        } finally {
            endRequest(c)
        }
    }

    // A camera may ignore Range and send the whole original. Never drain it for a thumbnail.
    internal fun InputStream.readAtMost(limit: Int): ByteArray {
        val bytes = ByteArray(limit)
        var used = 0
        while (used < limit) {
            val count = read(bytes, used, limit - used)
            if (count < 0) return bytes.copyOf(used)
            used += count
        }
        return bytes
    }

    /** Fetch an inclusive byte range from start to end. Null on error. */
    fun getRange(path: String, start: Long, end: Long): ByteArray? {
        val c = (URL("http://$ip$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 20000
            requestMethod = "GET"
            setRequestProperty("Range", "bytes=$start-$end")
        }
        return try {
            val code = c.responseCode
            if (code != 206 && !(code == 200 && start == 0L)) return null
            c.inputStream.use { it.readAtMost(Math.toIntExact(end - start + 1)) }
        } catch (_: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }

    /** Fetch a whole (small) file, e.g. a thumbnail. Null on error. */
    fun getBytes(path: String): ByteArray? {
        val c = open(path, "GET")
        return try {
            val code = c.responseCode
            if (code !in 200..299) null else c.inputStream.use { it.readBytes() }
        } catch (_: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }

    /** Outcome of a streamed download — see [download]. */
    enum class Fetch {
        /** The server sent the whole (remaining) body and closed cleanly. */
        DONE,
        /** The transfer started but ended early. Whatever arrived is valid; resume from the new length. */
        INTERRUPTED,
        /** A ranged request was answered `200` (whole file) instead of `206`. The body starts at byte 0,
         *  so appending it at the resume offset would corrupt the file — restart from zero instead. */
        RANGE_IGNORED,
        /** HTTP error status. Nothing was written. */
        FAILED,
    }

    /**
     * Stream a file to [out], starting at [rangeStart] (0 = whole file). [onProgress] gets the
     * running total-bytes-written.
     *
     * `Connection: close` is deliberate: a long transfer the camera cuts leaves a socket that must not
     * be reused, and Android's connection pool will otherwise hand the same dead socket to the very next
     * request — which then fails instantly with "unexpected end of stream" having moved no bytes.
     */
    fun download(path: String, out: OutputStream, rangeStart: Long, onProgress: (Long) -> Unit): Fetch =
        downloadDetailed(path, out, rangeStart, onProgress).fetch

    class FetchResult(
        val fetch: Fetch,
        val httpStatus: Int? = null,
        val cause: Throwable? = null,
        val sinkFailed: Boolean = false,
    )

    private companion object {
        val contentRange = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)
    }

    private class SinkWriteException(cause: IOException) : IOException(cause)

    internal class ResponseOverrun : IOException("Response exceeds requested range")

    private class DownloadSink(out: OutputStream) : FilterOutputStream(out) {
        private inline fun writing(block: () -> Unit) {
            try {
                block()
            } catch (e: IOException) {
                throw SinkWriteException(e)
            }
        }

        override fun write(b: Int) = writing { out.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) = writing { out.write(b, off, len) }
        override fun flush() = writing { out.flush() }
    }

    fun downloadDetailed(path: String, out: OutputStream, rangeStart: Long, onProgress: (Long) -> Unit): FetchResult =
        downloadPending(path, out, rangeStart, { true }, onProgress)

    internal fun downloadPending(
        path: String,
        out: OutputStream,
        rangeStart: Long,
        acceptLength: (Long) -> Boolean,
        onProgress: (Long) -> Unit,
    ): FetchResult {
        val c = open(path, "GET", rangeStart).apply { setRequestProperty("Connection", "close") }
        return try {
            beginRequest(c)
            val code = c.responseCode
            if (code == -1) throw IOException("Invalid HTTP response")
            // EOF may have arrived before the previous length check could reach the camera.
            if (code == 416 && rangeStart > 0) {
                val length = head(path)
                if (length >= 0 && (length < rangeStart || !acceptLength(length))) {
                    return FetchResult(Fetch.RANGE_IGNORED)
                }
                if (length == rangeStart) return FetchResult(Fetch.DONE)
            }
            if (code !in 200..299) {
                return FetchResult(Fetch.FAILED, httpStatus = code)
            }
            if (code != 200 && code != 206) throw IOException("Unexpected download status $code")
            val start = rangeStart.coerceAtLeast(0)
            val length = c.contentLengthLong
            val chunked = c.getHeaderField("Transfer-Encoding").equals("chunked", ignoreCase = true)
            var expected = length
            var last = if (length >= 0) length else Long.MAX_VALUE
            val bounds = c.getHeaderField("Content-Range")
            if (code == 206 || bounds != null) {
                val range = contentRange.matchEntire(bounds.orEmpty())
                    ?: throw IOException("Missing or invalid Content-Range")
                val (first, end, size) = range.destructured
                expected = size.toLong()
                val finalByte = end.toLong()
                val firstByte = first.toLong()
                if (finalByte < firstByte || finalByte >= expected) throw IOException("Unexpected response range")
                last = finalByte + 1
                if (length >= 0 && length != last - firstByte) throw IOException("Conflicting response lengths")
                val whole = firstByte == 0L && last == expected
                if (code == 200 && !whole) throw IOException("Partial body with whole-file status")
                if (start > 0 && whole) return FetchResult(Fetch.RANGE_IGNORED)
                if (firstByte != start) throw IOException("Unexpected response range")
            } else if (start > 0) {
                return FetchResult(Fetch.RANGE_IGNORED)
            }
            if (expected >= 0 && !acceptLength(expected)) return FetchResult(Fetch.RANGE_IGNORED)
            val sink = DownloadSink(out)
            val buf = ByteArray(65536)
            var total = start
            c.inputStream.use { ins ->
                while (true) {
                    if (cancelled) throw InterruptedException()
                    val n = ins.read(buf)
                    if (cancelled) throw InterruptedException()
                    if (n < 0) break
                    if (n > last - total) throw ResponseOverrun()
                    sink.write(buf, 0, n)
                    total += n
                    onProgress(total)
                }
            }
            // A close-delimited response alone cannot distinguish EOF from a dropped connection.
            if (expected < 0 && !chunked) {
                expected = head(path)
                if (expected < 0) throw IOException("Cannot verify download length")
                if (total > expected) throw ResponseOverrun()
                if (!acceptLength(expected)) return FetchResult(Fetch.RANGE_IGNORED)
            }
            if (expected >= 0 && total != expected) throw EOFException("Incomplete download")
            sink.flush()
            FetchResult(Fetch.DONE)
        } catch (e: Exception) {
            runCatching { out.flush() }   // keep whatever arrived, so the resume starts from it
            if (cancelled) return FetchResult(Fetch.INTERRUPTED, cause = InterruptedException())
            if (e is SinkWriteException) FetchResult(Fetch.INTERRUPTED, cause = e.cause, sinkFailed = true)
            else FetchResult(Fetch.INTERRUPTED, cause = e)
        } finally {
            endRequest(c)
        }
    }
}
