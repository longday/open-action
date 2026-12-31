package io.longday.openaction.net

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal class UnsupportedVideoMetadata(message: String) : IOException(message)
internal object DjiLocationCopy {
    private const val MAX_MOVIE_BYTES = 16 * 1024 * 1024
    private const val MAX_SAMPLE_BYTES = 64 * 1024
    private const val QUICKTIME_EPOCH = 2_082_844_800L

    fun write(input: FileChannel, output: FileChannel, checkpoint: () -> Unit): Boolean {
        val movie = readMovie(input, checkpoint)
        val location = movie.find(input, 0, Long.MAX_VALUE, checkpoint) ?: return false
        movie.tag(input, output, LocationTag(location.text), checkpoint)
        return true
    }

    /** Where an interval was recorded. Not [live] when the camera only repeated its last known position. */
    class Place(val text: String, val live: Boolean)

    fun find(input: FileChannel, startUs: Long, endUs: Long, checkpoint: () -> Unit): Place? =
        readMovie(input, checkpoint).find(input, startUs, endUs, checkpoint)

    /** Verified fixes of a recording. All times are on the camera's clock. */
    class Track(val startMs: Long, val endMs: Long, val fixes: List<GpsFix>)

    /** Null when the recording has no telemetry this app understands. */
    fun track(input: FileChannel, checkpoint: () -> Unit): Track? = try {
        readMovie(input, checkpoint).track(input, checkpoint)
    } catch (_: UnsupportedVideoMetadata) {
        null
    }

    /** Of all video and audio tracks. */
    fun sampleTables(input: FileChannel, checkpoint: () -> Unit): List<SampleTable> =
        readMovie(input, checkpoint).root.sampleTables()

    fun tag(input: FileChannel, output: FileChannel, location: LocationTag, checkpoint: () -> Unit) {
        readMovie(input, checkpoint).tag(input, output, location, checkpoint)
    }

    /** [estimate] gives a location when this interval has no live one. Metadata validation finishes before tag writes its first byte. Never retry a failed stream. */
    fun prepare(original: FileChannel, part: FileChannel, output: FileChannel, startUs: Long, endUs: Long,
                estimate: () -> LocationTag? = { null }, checkpoint: () -> Unit): Boolean {
        try {
            val place = find(original, startUs, endUs, checkpoint)
            val own = place?.let { LocationTag(it.text) }
            val location = if (place?.live == true) own else estimate() ?: own
            if (location != null) {
                tag(part, output, location, checkpoint)
                return true
            }
        } catch (_: UnsupportedVideoMetadata) {
            // Preserve existing tags and media when we cannot safely add a new location.
        }
        val buffer = ByteBuffer.allocateDirect(256 * 1024)
        part.position(0)
        while (true) {
            checkpoint()
            buffer.clear()
            if (part.read(buffer) < 0) break
            buffer.flip()
            output.writeAll(buffer)
        }
        return false
    }

    private fun readMovie(input: FileChannel, checkpoint: () -> Unit): Movie {
        var root: Box? = null
        var movieOffset = 0L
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
                    valid(root == null && prefix == 8 && size <= MAX_MOVIE_BYTES)
                    val movie = ByteBuffer.allocate(size.toInt())
                    input.readAt(movie, offset, movie.capacity())
                    root = Box(movie, 0, movie.capacity())
                    movieOffset = offset
                }
                "ftyp", "free", "wide", "skip" -> Unit
                else -> invalid()
            }
            offset += size
        }
        valid(mediaStart < mediaEnd)
        return Movie(root ?: invalid(), movieOffset, mediaStart, mediaEnd, end)
    }

    private class Movie(
        val root: Box, val offset: Long, val mediaStart: Long, val mediaEnd: Long, val end: Long,
    ) {
        fun find(input: FileChannel, startUs: Long, endUs: Long, checkpoint: () -> Unit): Place? =
            root.telemetry()?.location(input, mediaStart, mediaEnd, startUs, endUs, checkpoint)

        fun track(input: FileChannel, checkpoint: () -> Unit): Track? =
            root.telemetry()?.track(input, mediaStart, mediaEnd, checkpoint)

        fun tag(input: FileChannel, output: FileChannel, location: LocationTag, checkpoint: () -> Unit) {
            val additions = root.addLocation(location)
            val block = ByteBuffer.allocateDirect(1024 * 1024)
            fun copy(start: Long, until: Long) {
                var pos = start
                while (pos < until) {
                    checkpoint()
                    val count = minOf(block.capacity().toLong(), until - pos).toInt()
                    block.clear().limit(count)
                    while (block.hasRemaining()) {
                        if (input.read(block, pos + block.position()) <= 0) throw IOException("Incomplete video data")
                    }
                    block.flip()
                    output.writeAll(block)
                    pos += count
                }
            }
            copy(0, offset)
            // MediaMuxer can put moov before mdat. Leave an equal-sized free box and
            // append the edited movie, so even 64-bit chunk offsets stay unchanged.
            if (offset + root.end < end) {
                output.writeAll(ByteBuffer.wrap(ints(root.end, FREE)))
                copy(offset + 8, end)
            }
            checkpoint()
            for ((position, bytes) in additions.sortedBy { it.first }) {
                root.data.limit(position)
                output.writeAll(root.data)
                output.writeAll(ByteBuffer.wrap(bytes))
            }
            root.data.limit(root.end)
            output.writeAll(root.data)
        }
    }

    private const val FREE = 0x66726565
    private const val MDTA = 0x6d647461
    private const val VIDE = 0x76696465
    private const val SOUN = 0x736f756e
    private const val GPS_KEY = "com.apple.quicktime.location.ISO6709"
    private const val NOTE_KEY = "com.apple.quicktime.location.note"

    private fun ints(vararg values: Int) =
        ByteBuffer.allocate(values.size * 4).apply { values.forEach { putInt(it) } }.array()

    private fun atom(type: String, body: ByteArray) =
        ints(8 + body.size) + type.toByteArray(Charsets.ISO_8859_1) + body

    internal class Box(val data: ByteBuffer, val start: Int, val end: Int, val body: Int = start + 8) {
        fun addLocation(location: LocationTag): List<Pair<Int, ByteArray>> {
            val udta = child("udta")
            valid(udta?.child("©xyz") == null)
            // Android and QuickTime use a plain meta; ISO BMFF adds version/flags.
            val meta = child("meta")?.let {
                if (it.int(0) == 0) Box(data, it.start, it.end, it.body + 4) else it
            }
            val xyz = location.text.toByteArray(Charsets.US_ASCII)
            val userData = atom("©xyz", ints((xyz.size shl 16) or 0x15c7) + xyz)
            val entries = listOfNotNull(GPS_KEY to location.text, location.note?.let { NOTE_KEY to it })
            val names = entries.fold(byteArrayOf()) { all, (name, _) -> all + atom("mdta", name.toByteArray(Charsets.US_ASCII)) }
            fun items(before: Int) = entries.foldIndexed(byteArrayOf()) { index, all, (_, text) ->
                val value = atom("data", ints(1, 0) + text.toByteArray())
                all + ints(value.size + 8, before + index + 1) + value
            }
            val additions = mutableListOf<Pair<Int, ByteArray>>()
            fun insert(parent: Box, bytes: ByteArray) {
                additions.add(parent.end to bytes)
                parent.grow(bytes.size)
                if (parent !== this) grow(bytes.size)
            }
            if (udta != null) insert(udta, userData)
            if (meta == null) {
                val handler = atom("hdlr", ints(0, 0, MDTA, 0, 0, 0) + byteArrayOf(0))
                val keys = atom("keys", ints(0, entries.size) + names)
                insert(this, atom("meta", handler + keys + atom("ilst", items(0))))
            } else {
                valid(meta.required("hdlr").int(8) == MDTA)
                val keys = meta.required("keys")
                val list = meta.required("ilst")
                val count = keys.int(4)
                valid(keys.int(0) == 0 && count >= 0)
                var index = 0
                keys.forEachChild(keys.body + 8) { namespace, entry ->
                    valid(namespace != "mdta" || entry.end - entry.body != GPS_KEY.length ||
                        String(data.array(), entry.body, GPS_KEY.length, Charsets.US_ASCII) != GPS_KEY)
                    index++
                }
                valid(index == count)
                data.putInt(keys.body + 4, count + entries.size)
                val added = items(count)
                insert(keys, names)
                insert(list, added)
                meta.grow(names.size + added.size)
            }
            if (udta == null) insert(this, atom("udta", userData))
            return additions
        }

        private fun grow(size: Int) {
            data.putInt(start, data.getInt(start) + size)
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

        private inline fun forEachChild(from: Int = body, action: (String, Box) -> Unit) {
            var pos = from
            while (pos < end) {
                valid(end - pos >= 8)
                val size = data.getInt(pos)
                valid(size in 8..end - pos)
                action(data.fourcc(pos + 4), Box(data, pos, pos + size))
                pos += size
            }
        }

        private fun required(type: String) = child(type) ?: invalid()

        fun sampleTables(): List<SampleTable> = buildList {
            forEachChild { name, track ->
                if (name != "trak") return@forEachChild
                val media = track.required("mdia")
                val handler = media.required("hdlr").int(8)
                if (handler != VIDE && handler != SOUN) return@forEachChild
                val samples = media.required("minf").required("stbl")
                val sizes = samples.required("stsz")
                valid(sizes.int(8) >= 0)
                add(SampleTable(handler == VIDE, media.timescale(), sizes, samples.required("stts"), samples.child("ctts"), samples.child("stss")))
            }
        }

        private fun timescale(): Int {
            val header = required("mdhd")
            val scale = when (header.int(0)) {
                0 -> header.int(12)
                0x01000000 -> header.int(20)
                else -> invalid()
            }
            valid(scale > 0)
            return scale
        }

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
                val scale = media.timescale()
                valid(creation in QUICKTIME_EPOCH..255_485_232_000L)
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

    internal class Table(
        val start: Long, val scale: Int, val ticks: Int, val sizes: Box,
        val offsets: Box, val stride: Int, val count: Int,
    ) {
        fun location(
            input: FileChannel, mediaStart: Long, mediaEnd: Long,
            startUs: Long, endUs: Long, checkpoint: () -> Unit,
        ): Place? {
            if (startUs >= endUs) return null
            var first: GpsReading? = null
            var live: GpsFix? = null
            scan(input, mediaStart, mediaEnd, startUs, endUs, checkpoint, { live != null }) { _, reading ->
                val known = first
                if (known == null) first = reading
                // A clock that jumps shows that the first position was an old one.
                else if (reading.seconds != known.seconds) live = if (reading.seconds - known.seconds <= 1) known.fix else reading.fix
            }
            return live?.let { Place(it.text, true) } ?: first?.let { Place(it.fix.text, false) }
        }

        fun track(input: FileChannel, mediaStart: Long, mediaEnd: Long, checkpoint: () -> Unit): Track {
            val fixes = ArrayList<GpsFix>()
            scan(input, mediaStart, mediaEnd, 0, Long.MAX_VALUE, checkpoint, { false }) { gps, reading ->
                gps.accept(reading)?.let { fixes += it.copy(atMs = start * 1000 + it.atMs) }
            }
            return Track(start * 1000, start * 1000 + count.toLong() * ticks / scale * 1000, fixes)
        }

        /** Checks the whole table, but reads no samples after [enough]. */
        private inline fun scan(
            input: FileChannel, mediaStart: Long, mediaEnd: Long, startUs: Long, endUs: Long,
            checkpoint: () -> Unit, enough: () -> Boolean, found: (DjiTimedGps, GpsReading) -> Unit,
        ) {
            val gps = DjiTimedGps()
            val sample = ByteBuffer.allocate(MAX_SAMPLE_BYTES)
            var previousEnd = mediaStart
            for (index in 0 until count) {
                if (index % 64 == 0) checkpoint()
                val pos = 8 + index * stride
                val offset = if (stride == 8) offsets.long(pos) else offsets.int(pos).toLong() and 0xffffffffL
                val size = if (sizes.int(4) == 0) sizes.int(12 + index * 4) else sizes.int(4)
                valid(size in 1..MAX_SAMPLE_BYTES && offset >= previousEnd && offset <= mediaEnd - size)
                previousEnd = offset + size
                if (enough()) continue
                val time = index.toLong() * ticks
                valid(time / scale < Long.MAX_VALUE / 1_000_000)
                val sampleUs = time / scale * 1_000_000 + time % scale * 1_000_000 / scale
                if (sampleUs >= endUs) break
                if (sampleUs < startUs && gps.schemaSeen) continue
                input.readAt(sample, offset, size)
                val reading = gps.read(sample, sampleUs / 1000)
                if (reading != null && sampleUs >= startUs) found(gps, reading)
            }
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

    internal fun valid(condition: Boolean) { if (!condition) invalid() }
    private fun invalid(): Nothing = throw UnsupportedVideoMetadata("Invalid or unsupported MP4 layout")
}
