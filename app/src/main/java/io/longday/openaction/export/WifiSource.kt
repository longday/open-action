package io.longday.openaction.export

import io.longday.openaction.camera.PathAddressing
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.MediaSession
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred

/** The camera's media server. */
internal class CameraHttp(private val host: String, private val open: () -> Socket = ::Socket) {
    private class Reply(val status: Int, val length: Long, private val socket: Socket, val body: InputStream) : Closeable {
        override fun close() = socket.close()
    }

    private fun request(method: String, path: String, header: String = ""): Reply {
        val socket = open()
        try {
            socket.connect(InetSocketAddress(host, 80), CONNECT_MS)
            socket.soTimeout = READ_MS
            socket.getOutputStream().write("$method $path HTTP/1.1\r\nHost: $host\r\n${header}Connection: close\r\n\r\n".toByteArray())
            val input = socket.getInputStream().buffered(BUFFER)
            val lines = generateSequence { line(input).ifEmpty { null } }.take(50).toList()
            val status = lines.firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: throw IOException("Bad camera reply")
            val length = lines.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()?.toLongOrNull() ?: -1
            return Reply(status, length, socket, input)
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    private fun line(input: InputStream): String {
        val text = StringBuilder()
        while (true) {
            val next = input.read()
            if (next < 0) throw IOException("Camera closed the connection")
            if (next == '\n'.code) return text.toString().trimEnd('\r')
            if (text.length == 1024) throw IOException("Bad camera reply")
            text.append(next.toChar())
        }
    }

    /** Null only when the camera says there is no such file. Any other answer proves nothing. */
    fun length(path: String): Long? = request("HEAD", path).use {
        when {
            it.status == 404 -> null
            it.status == 200 && it.length > 0 -> it.length
            else -> throw IOException("Camera did not report the file length")
        }
    }

    fun read(path: String, offset: Long, size: Int): ByteArray =
        request("GET", path, "Range: bytes=$offset-${offset + size - 1}\r\n").use {
            if (it.status != 206 || it.length != size.toLong()) throw IOException("Camera ignored the range")
            ByteArray(size).also { data -> DataInputStream(it.body).readFully(data) }
        }

    /** [bytes] is the whole file's length: another length means another file. */
    fun copy(path: String, offset: Long, bytes: Long, sink: (ByteArray, Int) -> Unit) =
        request("GET", path, "Range: bytes=$offset-${bytes - 1}\r\n").use {
            if (it.status != 206 || it.length != bytes - offset) throw IOException("Camera ignored the range")
            val buffer = ByteArray(BUFFER)
            var left = it.length
            while (left > 0) {
                val count = it.body.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (count < 0) throw IOException("Camera closed the connection")
                sink(buffer, count)
                left -= count
            }
        }

    private companion object {
        const val CONNECT_MS = 5000
        const val READ_MS = 20_000
        const val BUFFER = 256 * 1024
    }
}

/** Originals over the camera's own Wi-Fi, on a session that Files has already opened. */
internal class WifiSource(
    private val session: MediaSession,
    private val firstPage: List<CameraFile>,
    private val http: CameraHttp,
    /** Finds which camera store holds each file of an older page. */
    private val resolve: (List<CameraFile>) -> List<CameraFile>,
    private val release: () -> Unit,
) : ExportSource {
    /** Set when Android drops the camera's network. The same address may then belong to another device. */
    @Volatile var lost = false
    private val records = CompletableDeferred<Unit>()
    /** Locations of originals that have a preview, or may have one. */
    private val previewed = HashSet<String>()

    init {
        session.onRecording = { records.complete(Unit) }
        if (session.recording) records.complete(Unit)
    }

    override suspend fun recording() = records.await()

    private fun <T> online(block: () -> T): T {
        if (lost) throw SourceLost()
        return try {
            block()
        } catch (e: IOException) {
            throw if (lost) SourceLost(e) else e
        }
    }

    override fun list(previews: Boolean, progress: (Int, Int) -> Unit, checkpoint: () -> Unit): ExportSource.Listing {
        val files = firstPage.toMutableList()
        var misses = 0
        while (session.moreAvailable && misses < TRIES) {
            checkpoint()
            progress(0, files.size)
            val page = online { session.fetchNextPage() }
            // An empty page is the end only when the session also says so.
            if (page.isEmpty()) misses++
            else {
                misses = 0
                files += online { resolve(page) }
            }
        }
        if (lost) throw SourceLost()
        var complete = !session.moreAvailable && !session.listingGap
        val handles = files.groupingBy { it.handle }.eachCount()
        val clips = ArrayList<Clip>()
        var unreadable = 0
        for ((index, file) in files.withIndex()) {
            checkpoint()
            progress(index, files.size)
            if (!ExportSource.original(file.name)) continue
            val frames = if (file.isBurst) frames(file) else listOf(file)
            if (file.isBurst && frames.size == 1 && nextFrameExists(file)) complete = false
            for (frame in frames) {
                val sidecar = frame.sidecarCandidate()?.path
                val sidecarBytes = sidecar?.let { length(it, file.storage) } ?: 0
                // Deleting an entry may take the rest of its group along.
                val alone = !file.isBurst && sidecarBytes == 0L && !file.handleShared && !file.recoveredPath && handles[file.handle] == 1
                val bytes = length(frame.path, file.storage)
                if (bytes <= 0) unreadable++
                else {
                    val original = Clip(frame.path, bytes, PathAddressing.byPath(file.storage, frame.path), if (alone) file.handle else 0)
                    clips += original
                    val preview = if (previews && original.video) file.proxyPath ?: PathAddressing.derivedPreview(frame.path) else null
                    val previewBytes = preview?.let { length(it, file.storage) } ?: 0
                    if (previewBytes != 0L) previewed += original.location
                    if (preview != null && previewBytes > 0) {
                        clips += Clip(preview, previewBytes, PathAddressing.byPath(file.storage, preview), previewOf = original.location)
                    } else if (previewBytes < 0) unreadable++
                }
                if (sidecar != null && sidecarBytes > 0) {
                    clips += Clip(sidecar, sidecarBytes, PathAddressing.byPath(file.storage, sidecar))
                } else if (sidecarBytes < 0) unreadable++
            }
        }
        // A handle can only be trusted when nothing else on the camera could share it.
        val listed = if (complete) clips else clips.map { Clip(it.path, it.bytes, it.location, previewOf = it.previewOf) }
        return ExportSource.Listing(listed, unreadable, complete)
    }

    /** Only the first frame when the camera did not list the rest. */
    private fun frames(lead: CameraFile): List<CameraFile> {
        val frames = online { session.expandBurstGroup(lead) }
        return if (frames.size > 1 || !nextFrameExists(lead)) frames else online { session.expandBurstGroup(lead) }
    }

    private fun nextFrameExists(frame: CameraFile): Boolean {
        val next = "%03d".format(Locale.ROOT, frame.subIndex + 1)
        return length(frame.path.replace(FRAME, next), frame.storage) != 0L
    }

    /** 0 when there is no such file, negative when the camera gave no clear answer. */
    private fun length(path: String, storage: Int): Long = online {
        val url = PathAddressing.byPath(storage, path)
        repeat(TRIES) {
            try {
                return@online http.length(url) ?: 0
            } catch (e: IOException) {
                if (lost) throw e
            }
        }
        -1
    }

    override fun read(clip: Clip, offset: Long, size: Int) = online { http.read(clip.location, offset, size) }

    override fun copy(clip: Clip, offset: Long, sink: (ByteArray, Int) -> Unit) =
        online { http.copy(clip.location, offset, clip.bytes, sink) }

    override fun delete(clip: Clip, preview: Boolean): Boolean {
        // The camera deletes a video together with its preview.
        if (clip.handle == 0L || !preview && clip.location in previewed) return false
        // The same path on the card and in internal memory cannot be told apart by the camera's handle.
        val stored = online { STORES.map { PathAddressing.byPath(it, clip.path) }.filter { http.length(it) != null } }
        return stored.singleOrNull() == clip.location && session.deleteFiles(listOf(clip.handle)) == 0
    }

    override fun close() {
        session.onRecording = null
        release()
    }

    private companion object {
        val STORES = 0..1
        const val TRIES = 3
        val FRAME = Regex("""\d{3}(?=\.\w+$)""")
    }
}
