package dev.konraditurbe.osmosis.net

import java.io.FileOutputStream
import java.io.IOException

/** One attempt on an existing pending item. HTTP length survives worker replacement; the
 * manifest estimate is not accurate enough to certify a resume or a completed file. */
internal class PendingDownload(
    private val expectedLength: Long,
    private val completedLength: Long,
    private val rememberExpected: (Long) -> Unit,
    private val rememberCompleted: (Long) -> Unit,
) {
    var offset = 0L
        private set
    var after = 0L
        private set
    private var complete = false

    fun transfer(
        file: FileOutputStream,
        http: HttpClient,
        path: String,
        tick: (Long) -> Unit,
    ): HttpClient.FetchResult {
        val channel = file.channel
        offset = channel.size()
        if (completedLength == offset && (expectedLength < 0 || expectedLength == offset)) {
            // Earlier publication failed after the complete transfer was checkpointed.
            after = offset
            complete = true
            return HttpClient.FetchResult(HttpClient.Fetch.DONE)
        }
        if (completedLength >= 0) rememberCompleted(-1L)
        channel.position(offset)
        var written = offset
        val result = http.downloadPending(path, file, offset, { length ->
            // A replacement at the same path cannot share the old prefix.
            val compatible = offset == 0L || expectedLength < 0 || length == expectedLength
            if (compatible && length != expectedLength) rememberExpected(length)
            compatible
        }) { total ->
            written = total
            tick(total)
        }
        if (result.cause is HttpClient.ResponseOverrun) {
            // A late overrun invalidates earlier buffers from the same response.
            channel.truncate(offset)
        } else if (result.fetch == HttpClient.Fetch.RANGE_IGNORED) {
            channel.truncate(0)
            rememberExpected(-1L)
        }
        after = channel.size()
        if (result.fetch == HttpClient.Fetch.DONE) {
            if (after != written) throw IOException("Stored length differs from received bytes")
            rememberCompleted(after)
            complete = true
        }
        return result
    }

    fun publishIfComplete(publish: () -> Unit): Boolean {
        if (!complete) return false
        publish()
        complete = false
        return true
    }
}
