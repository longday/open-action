package io.longday.openaction.net

import java.nio.ByteBuffer

/** Read the first djmd sample, not the video or even the whole moov. Large sample tables
 * are skipped by size: only their headers and first entries are needed for frame zero. */
internal class DjiPreviewSample(
    private val size: Long,
    private val range: (Long, Long) -> ByteArray?,
) {
    private var requests = 0
    private val headers = ArrayList<Pair<Long, ByteBuffer>>()
    private var movieEnd = 0L
    private var boxes = 0

    private fun valid(ok: Boolean) {
        if (!ok) throw UnsupportedVideoMetadata("Invalid or unsupported preview metadata")
    }

    // At most 16 requests, 15 x 4 KiB of headers + one 64 KiB sample. No read-ahead in mdat.
    private fun read(at: Long, length: Int): ByteBuffer {
        valid(at >= 0 && at <= size - length && ++requests <= 16 && !Thread.currentThread().isInterrupted)
        val bytes = range(at, at + length - 1) ?: throw UnsupportedVideoMetadata("Range unavailable")
        valid(bytes.size == length)
        return ByteBuffer.wrap(bytes)
    }

    private fun header(at: Long, count: Int): ByteBuffer {
        if (movieEnd == 0L) return read(at, count)
        // Table validation revisits the first entries after scanning the remaining tracks.
        // Retain only the already bounded moov windows for this one sample lookup.
        for (i in headers.indices.reversed()) {
            val (base, window) = headers[i]
            if (at >= base && at - base <= window.limit() - count) {
                window.position((at - base).toInt())
                return window
            }
        }
        val window = read(at, minOf(4096L, movieEnd - at).toInt())
        headers.add(at to window)
        return window
    }

    private inner class Box(val body: Long, val end: Long) {
        val length get() = end - body
        fun int(offset: Int): Int {
            valid(length >= offset + 4)
            return header(body + offset, 4).int
        }

        inline fun children(visit: (String, Box) -> Unit) {
            var pos = body
            while (pos < end) {
                valid(++boxes <= 512 && end - pos >= 8)
                val data = header(pos, 8)
                var bytes = data.int.toLong() and 0xffffffffL
                val type = String(data.array(), data.position(), 4, Charsets.US_ASCII)
                val prefix = if (bytes == 1L) 16 else 8
                if (prefix == 16) {
                    valid(end - pos >= 16)
                    bytes = header(pos + 8, 8).long
                }
                valid(bytes >= prefix && bytes <= end - pos)
                visit(type, Box(pos + prefix, pos + bytes))
                pos += bytes
            }
        }

        fun child(name: String): Box? {
            var result: Box? = null
            children { type, box ->
                if (type == name) {
                    valid(result == null)
                    result = box
                }
            }
            return result
        }
    }

    fun first(): ByteBuffer? {
        var movie: Box? = null
        var media: Box? = null
        Box(0, size).children { type, box ->
            when (type) {
                "moov" -> { valid(movie == null); movie = box }
                "mdat" -> { valid(media == null); media = box }
                "ftyp", "free", "skip", "wide" -> Unit
                else -> valid(false)
            }
        }
        val data = media ?: return null
        val root = movie ?: return null
        movieEnd = root.end
        var track: Map<String, Box>? = null
        root.children tracks@{ type, box ->
            if (type != "trak") return@tracks
            val table = box.child("mdia")?.child("minf")?.child("stbl") ?: return@tracks
            val fields = mutableMapOf<String, Box>()
            table.children { key, entry ->
                when (key) {
                    "stsd" -> {
                        // Do not walk large video/audio/debug sample tables just to revisit stsd.
                        if (entry.int(12) != 0x646a6d64) return@tracks // not djmd
                        valid(fields.put(key, entry) == null)
                    }
                    "stsc", "stsz", "stco", "co64" -> valid(fields.put(key, entry) == null)
                }
            }
            val desc = fields["stsd"] ?: return@tracks
            valid(track == null && desc.int(0) == 0 && desc.int(4) == 1)
            valid(desc.int(8) >= 16 && desc.int(8).toLong() == desc.length - 8)
            track = fields
        }
        val table = track ?: return null
        val chunks = table["stsc"] ?: return null
        val sizes = table["stsz"] ?: return null
        val small = table["stco"]
        val large = table["co64"]
        valid(small == null || large == null)
        val offsets = small ?: large ?: return null
        val stride = if (small == null) 8 else 4
        valid(chunks.int(0) == 0 && sizes.int(0) == 0 && offsets.int(0) == 0)
        val count = sizes.int(8)
        val chunkCount = offsets.int(4)
        valid(chunkCount in 1..count && offsets.length == 8 + stride.toLong() * chunkCount)
        valid(chunks.int(4) in 1..chunkCount && chunks.length == 8 + 12L * chunks.int(4))
        valid(chunks.int(8) == 1 && chunks.int(12) in 1..count && chunks.int(16) == 1)
        val fixed = sizes.int(4)
        valid(sizes.length == 12L + if (fixed == 0) 4L * count else 0L)
        val length = if (fixed == 0) sizes.int(12) else fixed
        val at = if (stride == 8) header(offsets.body + 8, 8).long else offsets.int(8).toLong() and 0xffffffffL
        valid(length in 1..65536 && at >= data.body && at <= data.end - length)
        return read(at, length)
    }
}
