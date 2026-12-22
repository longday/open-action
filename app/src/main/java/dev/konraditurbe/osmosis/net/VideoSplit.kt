package dev.konraditurbe.osmosis.net

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.Closeable
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer

/** Stream-copy a local MP4. The caller owns the descriptors and publishes both parts together. */
internal object VideoSplit {
    fun write(
        input: FileDescriptor,
        first: FileDescriptor,
        second: FileDescriptor,
        positionUs: Long,
        checkpoint: () -> Unit
    ): Long? {
        checkpoint()
        if (positionUs <= 0) return null
        val source = MediaExtractor()
        try {
            source.setDataSource(input)
            val tracks = arrayOfNulls<MediaFormat>(source.trackCount)
            var video = -1
            for (index in tracks.indices) {
                val format = source.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    if (video >= 0) throw IOException("Multiple video tracks")
                    video = index
                } else if (!mime.startsWith("audio/")) continue
                tracks[index] = format
                source.selectTrack(index)
            }
            if (video < 0) throw IOException("No video track")
            val format = tracks[video]!!
            val durationUs = format.getLong(MediaFormat.KEY_DURATION, Long.MAX_VALUE)
            val splitUs = findSplitUs(positionUs, durationUs) { targetUs ->
                nextKeyframe(input, video, targetUs, checkpoint)
            } ?: return null

            val rotation = format.getInteger(MediaFormat.KEY_ROTATION, 0)
            Part(first).use { left ->
                Part(second).use { right ->
                    left.start(tracks, rotation)
                    right.start(tracks, rotation)
                    val timeline = SplitTimeline(source.sampleTime, splitUs)
                    val info = MediaCodec.BufferInfo()
                    var buffer: ByteBuffer? = null
                    while (true) {
                        checkpoint()
                        val index = source.sampleTrackIndex
                        if (index < 0) break
                        val flags = source.sampleFlags
                        if (flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0)
                            throw IOException("Unsupported sample flags")
                        val sync = flags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                        val size = sampleSize(source.sampleSize)
                        if (buffer == null || buffer.capacity() < size) {
                            val capacity = Integer.highestOneBit(maxOf(size - 1, 1)) * 2
                            buffer = ByteBuffer.allocateDirect(capacity)
                        }
                        buffer.clear()
                        if (source.readSampleData(buffer, 0) != size) throw IOException("Incomplete sample")
                        val pts = source.sampleTime
                        val origin = timeline.originUs(pts, index == video, sync)
                        val part = if (origin == splitUs) right else left
                        info.set(0, size, pts - origin, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        part.write(index, buffer, info)
                        source.advance()
                    }
                    if (!timeline.hasSecondVideo) return null
                    left.stop()
                    right.stop()
                }
            }
            checkpoint()
            return splitUs
        } finally {
            source.release()
        }
    }

    // Seek only the video probe. The actual copy starts from the untouched extractor so even
    // audio preceding the first video sync frame is retained, without seeking at the cut.
    private fun nextKeyframe(input: FileDescriptor, video: Int, targetUs: Long, checkpoint: () -> Unit): Long? {
        val probe = MediaExtractor()
        try {
            probe.setDataSource(input)
            probe.selectTrack(video)
            if (probe.sampleTrackIndex < 0) return null
            val firstUs = probe.sampleTime
            probe.seekTo(targetUs, MediaExtractor.SEEK_TO_NEXT_SYNC)
            while (probe.sampleTrackIndex >= 0) {
                checkpoint()
                val time = probe.sampleTime
                if (time > firstUs && time >= targetUs && probe.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                    return time
                probe.advance()
            }
            return null
        } finally {
            probe.release()
        }
    }

    private class Part(fd: FileDescriptor) : Closeable {
        private val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private lateinit var mapping: IntArray

        fun start(tracks: Array<MediaFormat?>, rotation: Int) {
            mapping = IntArray(tracks.size) { tracks[it]?.let(muxer::addTrack) ?: -1 }
            muxer.setOrientationHint(rotation)
            muxer.start()
        }

        fun write(index: Int, buffer: ByteBuffer, info: MediaCodec.BufferInfo) =
            muxer.writeSampleData(mapping[index], buffer, info)

        fun stop() = muxer.stop()
        override fun close() = muxer.release()
    }

    internal inline fun findSplitUs(positionUs: Long, durationUs: Long, nextSync: (Long) -> Long?): Long? {
        if (positionUs <= 0 || positionUs >= durationUs) return null
        return nextSync(positionUs)?.takeIf { it >= positionUs && it < durationUs }
    }

    internal fun sampleSize(bytes: Long): Int {
        // Bound allocations using actual sample sizes, not an untrusted format-wide maximum.
        if (bytes !in 1L..32L * 1024 * 1024) throw IOException("Invalid sample size")
        return bytes.toInt()
    }
}

/** Route by presentation time, not by the order audio and video arrive at the muxer. */
internal class SplitTimeline(private val startUs: Long, private val splitUs: Long) {
    private var hasFirstVideo = false
    var hasSecondVideo = false
        private set

    fun originUs(pts: Long, video: Boolean, sync: Boolean): Long {
        if (pts < startUs) throw IOException("Invalid sample timestamp")
        if (pts < splitUs) {
            if (video) {
                if (hasSecondVideo || (!hasFirstVideo && !sync)) throw IOException("Unsupported video boundary")
                hasFirstVideo = true
            }
            return startUs
        }
        if (video && !hasSecondVideo) {
            if (!hasFirstVideo || pts != splitUs || !sync) throw IOException("Missing split keyframe")
            hasSecondVideo = true
        }
        return splitUs
    }
}
