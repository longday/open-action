package dev.konraditurbe.osmosis.net

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Action 6 originals have one mdat followed by a terminal moov. Grow only the latter:
 * every media byte (including private tracks) remains at its original absolute offset. */
internal object DjiLocationCopy {
    private const val MAX_MOVIE_BYTES = 16 * 1024 * 1024
    private const val MAX_SAMPLE_BYTES = 64 * 1024
    private const val QUICKTIME_EPOCH = 2_082_844_800L

    fun write(input: FileChannel, output: FileChannel, checkpoint: () -> Unit): Boolean {
        val header = ByteBuffer.allocate(16)
        val end = input.size()
        var offset = 0L
        var mediaStart = 0L
        var mediaEnd = 0L
        while (offset < end) {
            checkpoint()
            input.readAt(header, offset, 8)
            var size = header.uint(0)
            val type = header.fourcc(4)
            var prefix = 8
            if (size == 1L) {
                input.readAt(header, offset + 8, 8)
                size = header.long
                prefix = 16
            }
            valid(size >= prefix && size <= end - offset)
            when (type) {
                "mdat" -> {
                    valid(mediaStart == 0L)
                    mediaStart = offset + prefix
                    mediaEnd = offset + size
                }
                "moov" -> {
                    valid(prefix == 8 && size <= MAX_MOVIE_BYTES)
                    val movie = ByteBuffer.allocate(size.toInt())
                    input.readAt(movie, offset, movie.capacity())
                    val root = Box(movie, 0, movie.capacity())
                    val table = root.telemetry() ?: return false
                    valid(mediaStart < mediaEnd && offset + size == end)
                    val location = table.location(input, mediaStart, mediaEnd, checkpoint) ?: return false
                    root.copyWithLocation(input, output, offset, location, checkpoint)
                    return true
                }
                "ftyp", "free", "wide", "skip" -> Unit
                else -> invalid()
            }
            offset += size
        }
        invalid()
    }

    private class Box(val data: ByteBuffer, val start: Int, val end: Int) {
        val body = start + 8

        fun copyWithLocation(
            input: FileChannel, output: FileChannel, movieOffset: Long,
            location: String, checkpoint: () -> Unit,
        ) {
            val udta = child("udta")
            valid(udta?.child("©xyz") == null)
            val insert = udta?.end ?: end
            val xyz = location.toByteArray(Charsets.US_ASCII)
            val extra = ByteBuffer.allocate(xyz.size + if (udta == null) 20 else 12)
            if (udta == null) {
                extra.putInt(extra.capacity()).putInt(0x75647461) // udta
            } else {
                data.putInt(udta.start, udta.end - udta.start + extra.capacity())
            }
            extra.putInt(xyz.size + 12).putInt(0xa978797a.toInt()) // ©xyz
            extra.putShort(xyz.size.toShort()).putShort(0x15c7).put(xyz).flip()
            data.putInt(0, end + extra.capacity())

            val block = ByteBuffer.allocateDirect(minOf(movieOffset, 1024L * 1024).toInt())
            var copied = 0L
            while (copied < movieOffset) {
                checkpoint()
                val count = minOf(block.capacity().toLong(), movieOffset - copied).toInt()
                input.readAt(block, copied, count)
                output.writeAll(block)
                copied += count
            }
            checkpoint()
            data.limit(insert)
            output.writeAll(data)
            output.writeAll(extra)
            data.limit(end)
            output.writeAll(data)
        }

        fun int(offset: Int): Int {
            valid(end - body >= offset + 4)
            return data.getInt(body + offset)
        }

        fun long(offset: Int): Long {
            valid(end - body >= offset + 8)
            return data.getLong(body + offset)
        }

        fun child(type: String): Box? {
            var found: Box? = null
            forEachChild { name, box ->
                if (name == type) {
                    valid(found == null)
                    found = box
                }
            }
            return found
        }

        private inline fun forEachChild(action: (String, Box) -> Unit) {
            var pos = body
            while (pos < end) {
                valid(end - pos >= 8)
                val size = data.getInt(pos)
                valid(size in 8..end - pos)
                action(data.fourcc(pos + 4), Box(data, pos, pos + size))
                pos += size
            }
        }

        private fun required(type: String) = child(type) ?: invalid()

        fun telemetry(): Table? {
            var table: Table? = null
            forEachChild { name, track ->
                if (name != "trak") return@forEachChild
                val media = track.required("mdia")
                val samples = media.required("minf").required("stbl")
                val description = samples.required("stsd")
                if (description.int(12) != 0x646a6d64) return@forEachChild // djmd
                valid(table == null && description.int(0) == 0 && description.int(4) == 1)
                valid(description.int(8) >= 16 && description.int(8) == description.end - description.body - 8)
                valid(samples.child("ctts") == null)
                // Only identity edits map media time directly to elapsed recording time.
                track.child("edts")?.required("elst")?.let { edits ->
                    valid(edits.int(0) == 0 && edits.int(4) == 1 && edits.int(12) == 0 && edits.int(16) == 65536)
                }
                val movieHeader = required("mvhd")
                val creation = when (movieHeader.int(0)) {
                    0 -> movieHeader.int(4).toLong() and 0xffffffffL
                    0x01000000 -> movieHeader.long(4)
                    else -> invalid()
                }
                val mdhd = media.required("mdhd")
                val scale = when (mdhd.int(0)) {
                    0 -> mdhd.int(12)
                    0x01000000 -> mdhd.int(20)
                    else -> invalid()
                }
                valid(scale > 0 && creation in QUICKTIME_EPOCH..255_485_232_000L)
                val chunks = samples.required("stsc")
                val times = samples.required("stts")
                val sizes = samples.required("stsz")
                val small = samples.child("stco")
                val large = samples.child("co64")
                valid((small == null) != (large == null))
                val offsets = small ?: large ?: invalid()
                val stride = if (small == null) 8 else 4
                // The camera stores one frame per chunk, at a constant tick interval.
                valid(chunks.int(0) == 0 && times.int(0) == 0 && offsets.int(0) == 0 && sizes.int(0) == 0)
                valid(chunks.end - chunks.body == 20 && times.end - times.body == 16)
                valid(chunks.int(4) == 1 && chunks.int(8) == 1 && chunks.int(12) == 1 && chunks.int(16) == 1)
                val count = offsets.int(4)
                valid(count in 1..1_000_000 && offsets.end - offsets.body == 8 + stride * count)
                valid(times.int(4) == 1 && times.int(8) == count && times.int(12) > 0)
                valid(sizes.int(8) == count && sizes.end - sizes.body == 12 + if (sizes.int(4) == 0) count * 4 else 0)
                table = Table(creation - QUICKTIME_EPOCH, scale, times.int(12), sizes, offsets, stride, count)
            }
            return table
        }
    }

    private class Table(
        val start: Long, val scale: Int, val ticks: Int, val sizes: Box,
        val offsets: Box, val stride: Int, val count: Int,
    ) {
        fun location(input: FileChannel, mediaStart: Long, mediaEnd: Long, checkpoint: () -> Unit): String? {
            val gps = DjiTimedGps(start)
            val sample = ByteBuffer.allocate(MAX_SAMPLE_BYTES)
            var result: String? = null
            var previousEnd = mediaStart
            for (index in 0 until count) {
                if (index % 64 == 0) checkpoint()
                val pos = 8 + index * stride
                val offset = if (stride == 8) offsets.long(pos) else offsets.int(pos).toLong() and 0xffffffffL
                val size = if (sizes.int(4) == 0) sizes.int(12 + index * 4) else sizes.int(4)
                valid(size in 1..MAX_SAMPLE_BYTES && offset >= previousEnd && offset <= mediaEnd - size)
                previousEnd = offset + size
                if (result == null) {
                    input.readAt(sample, offset, size)
                    result = gps.accept(sample, index.toLong() * ticks * 1000 / scale)
                }
            }
            return result
        }
    }

    private fun ByteBuffer.uint(pos: Int) = getInt(pos).toLong() and 0xffffffffL
    private fun ByteBuffer.fourcc(pos: Int) = String(array(), pos, 4, Charsets.ISO_8859_1)

    private fun FileChannel.readAt(buffer: ByteBuffer, offset: Long, size: Int) {
        buffer.clear().limit(size)
        while (buffer.hasRemaining()) valid(read(buffer, offset + buffer.position()) > 0)
        buffer.flip()
    }

    private fun FileChannel.writeAll(buffer: ByteBuffer) {
        while (buffer.hasRemaining()) if (write(buffer) <= 0) throw IOException("Cannot write video")
    }

    private fun valid(condition: Boolean) { if (!condition) invalid() }
    private fun invalid(): Nothing = throw IOException("Invalid or unsupported MP4 layout")
}
