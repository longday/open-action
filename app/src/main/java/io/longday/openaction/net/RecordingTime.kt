package io.longday.openaction.net

import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** MediaMuxer dates a video with the moment it is written. Galleries take that for the time it was shot. */
internal object RecordingTime {
    private const val QUICKTIME_EPOCH = 2_082_844_800L

    /** Dates [part], which starts [startUs] into [source], by the clock of [source]. An undated source changes nothing. */
    fun restore(source: FileDescriptor, part: FileDescriptor, startUs: Long) =
        restore(FileInputStream(source).channel, FileInputStream(part).channel, FileOutputStream(part).channel, startUs)

    internal fun restore(source: FileChannel, part: FileChannel, edit: FileChannel, startUs: Long) {
        var shot = 0L
        headers(source) { type, version, body ->
            if (type == "mvhd") shot = source.at(body + 4, if (version == 0) 4 else 8).run { if (version == 0) int.toLong() and 0xffffffffL else long }
        }
        // Cameras without a clock write zero or count from 1970.
        if (shot <= QUICKTIME_EPOCH) return
        val time = shot + startUs / 1_000_000
        headers(part) { _, version, body ->
            // The creation time, then the modification time.
            val times = ByteBuffer.allocate(if (version == 0) 8 else 16)
            repeat(2) { if (version == 0) times.putInt(time.toInt()) else times.putLong(time) }
            times.flip()
            var position = body + 4
            while (times.hasRemaining()) position += edit.write(times, position)
        }
    }

    /** Visits the header of the movie, of each track and of its media. */
    private fun headers(file: FileChannel, start: Long = 0, end: Long = file.size(), visit: (String, Int, Long) -> Unit) {
        var offset = start
        while (end - offset >= 8) {
            val header = file.at(offset, 8)
            var size = header.int.toLong() and 0xffffffffL
            val type = String(header.array(), 4, 4, Charsets.ISO_8859_1)
            var body = offset + 8
            if (size == 1L) {
                size = file.at(body, 8).long
                body += 8
            } else if (size == 0L) size = end - offset
            if (size < body - offset || size > end - offset) throw IOException("Invalid MP4 box")
            when (type) {
                "moov", "trak", "mdia" -> headers(file, body, offset + size, visit)
                "mvhd", "tkhd", "mdhd" -> visit(type, file.at(body, 4).get().toInt(), body)
            }
            offset += size
        }
    }

    private fun FileChannel.at(offset: Long, size: Int): ByteBuffer {
        val data = ByteBuffer.allocate(size)
        while (data.hasRemaining()) if (read(data, offset + data.position()) <= 0) throw IOException("Incomplete MP4")
        data.flip()
        return data
    }
}
