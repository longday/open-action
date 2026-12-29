package io.longday.openaction.nas

import io.longday.openaction.camera.PathAddressing
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.MediaSession
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/** What the phone holds of one received original, enough to recognize the camera's copy. */
internal class CameraCopy(val remote: String, val bytes: Long, private val samples: List<ByteArray>) {
    /** Start, middle and end. Reading a whole clip back would repeat the entire transfer. */
    fun matches(read: (Long, Int) -> ByteArray): Boolean =
        offsets(bytes).zip(samples).all { (offset, sample) -> read(offset, sample.size).contentEquals(sample) }

    /**
     * Returns this copy only if it was saved now. A digest from an earlier receipt does not prove the
     * phone still has that file, so the camera's copy of a repeated file must stay.
     */
    inline fun saveUnlessKnown(known: String?, digest: () -> String, save: () -> Unit): CameraCopy? {
        if (known != null && known == digest()) return null
        save()
        return this
    }

    companion object {
        private const val SAMPLE = 64 * 1024

        private fun offsets(bytes: Long) = listOf(0, (bytes - SAMPLE) / 2, bytes - SAMPLE).map { maxOf(it, 0) }

        fun of(source: Path, remote: String, bytes: Long): CameraCopy =
            FileChannel.open(source, READ, NOFOLLOW_LINKS).use { channel ->
                CameraCopy(remote, bytes, offsets(bytes).map { offset ->
                    val buffer = ByteBuffer.allocate(minOf(SAMPLE.toLong(), bytes - offset).toInt())
                    while (buffer.hasRemaining()) {
                        if (channel.read(buffer, offset + buffer.position()) < 0) throw IOException("Original was cut short")
                    }
                    buffer.array()
                })
            }
    }
}

/**
 * The camera's media server on whichever network it joined. Android's HTTP stack may use cleartext
 * only at the camera's own access point address, so this speaks the little it needs over a socket.
 */
internal class CameraHttp(private val host: String, private val open: () -> Socket = ::Socket) {
    private class Reply(val status: Int, val length: Long, private val socket: Socket, val body: InputStream) : Closeable {
        override fun close() = socket.close()
    }

    private fun request(method: String, path: String, header: String = ""): Reply {
        val socket = open()
        try {
            socket.connect(InetSocketAddress(host, 80), TIMEOUT_MS)
            socket.soTimeout = TIMEOUT_MS
            socket.getOutputStream().write("$method $path HTTP/1.1\r\nHost: $host\r\n${header}Connection: close\r\n\r\n".toByteArray())
            val input = socket.getInputStream().buffered()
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

    private companion object {
        const val TIMEOUT_MS = 5000
    }
}

/** Removes camera originals that are safe on the phone. Any doubt keeps the camera's copy. */
internal class CameraCleanup(private val session: MediaSession, private val http: CameraHttp) {
    /** Returns the copies whose deletion the camera confirmed. */
    fun delete(host: String, copies: List<CameraCopy>, checkpoint: () -> Unit): List<CameraCopy> {
        // A fresh and complete list: handles are reused after a deletion.
        val files = session.fetchFileList(host).toMutableList()
        if (files.isEmpty()) return emptyList()
        session.startKeepAlive()
        while (session.moreAvailable) {
            checkpoint()
            val page = session.fetchNextPage()
            if (page.isEmpty()) return emptyList()
            files += page
        }
        return copies.filter { copy ->
            checkpoint()
            val file = target(files, copy.remote) ?: return@filter false
            val url = try {
                val stored = STORES.map { PathAddressing.byPath(it, file.path) }.mapNotNull { url -> http.length(url)?.let { url to it } }
                // The same name on the card and in internal memory cannot be told apart by path.
                val (only, bytes) = stored.singleOrNull() ?: return@filter false
                only.takeIf { bytes == copy.bytes && copy.matches { offset, size -> http.read(only, offset, size) } }
            } catch (_: IOException) {
                null
            }
            url != null && session.deleteFiles(listOf(file.handle)) == 0
        }
    }

    companion object {
        private val STORES = 0..1

        fun target(files: List<CameraFile>, remote: String): CameraFile? {
            val file = files.filter { it.path == remote }.singleOrNull() ?: return null
            if (file.handle == 0L || file.handleShared || file.recoveredPath) return null
            return file.takeIf { files.count { other -> other.handle == file.handle } == 1 }
        }
    }
}
