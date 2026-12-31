package io.longday.openaction.net

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.Closeable
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer

/** Android seeks tracks independently. Resolve the video sync before seeking the audio tracks. */
internal inline fun MediaExtractor.selectAtVideoSync(video: Int, markUs: Long, include: (Int) -> Boolean): Long? {
    return selectAtVideoSync(video, markUs, trackCount, include, ::selectTrack,
        { seekTo(it, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }, { sampleTime })
}

internal inline fun selectAtVideoSync(
    video: Int, markUs: Long, trackCount: Int, include: (Int) -> Boolean,
    select: (Int) -> Unit, seekPrevious: (Long) -> Unit, sampleTime: () -> Long,
): Long? {
    select(video)
    val syncUs = if (markUs > 0) {
        seekPrevious(markUs)
        sampleTime().takeIf { it in 0..markUs } ?: throw IOException("Missing start frame")
    } else null
    for (index in 0 until trackCount) {
        if (index != video && include(index)) select(index)
    }
    if (syncUs != null) seekPrevious(syncUs)
    return syncUs
}

internal sealed interface VideoCut {
    data class Split(val positionUs: Long) : VideoCut
    data class Trim(val startUs: Long, val endUs: Long?) : VideoCut {
        fun valid(durationUs: Long) = startUs >= 0 && startUs < durationUs &&
            (endUs == null || endUs > startUs && endUs <= durationUs)
    }
}

/** Stream-copy the selected interval or both sides of a split. The caller owns the descriptors. */
internal object VideoSplit {
    fun write(
        input: FileDescriptor,
        first: FileDescriptor,
        second: FileDescriptor?,
        cut: VideoCut,
        checkpoint: () -> Unit
    ): LocalVideo.Result {
        checkpoint()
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
            }
            if (video < 0) throw IOException("No video track")
            val format = tracks[video]!!
            val durationUs = format.getLong(MediaFormat.KEY_DURATION)
            val trim = cut as? VideoCut.Trim
            val splitUs = if (cut is VideoCut.Split) {
                findSplitUs(cut.positionUs, durationUs) { nextKeyframe(input, video, it, checkpoint) }
                    ?: return LocalVideo.Result.NoKeyframe
            } else Long.MAX_VALUE
            if (trim != null && !trim.valid(durationUs)) throw IOException("Invalid trim interval")
            val endUs = trim?.endUs?.takeIf { it < durationUs }?.let {
                nextKeyframe(input, video, it, checkpoint)
            }
            val seekUs = source.selectAtVideoSync(video, trim?.startUs ?: 0) { tracks[it] != null }
            val startUs = seekUs ?: source.sampleTime
            val rotation = format.getInteger(MediaFormat.KEY_ROTATION, 0)
            Part(first).use { left ->
                second?.let(::Part).use { right ->
                    left.start(tracks, rotation)
                    right?.start(tracks, rotation)
                    val timeline = SplitTimeline(startUs, splitUs)
                    val info = MediaCodec.BufferInfo()
                    var buffer: ByteBuffer? = null
                    while (true) {
                        checkpoint()
                        val index = source.sampleTrackIndex
                        if (index < 0) break
                        val pts = source.sampleTime
                        if (seekUs != null && pts < seekUs) {
                            source.advance()
                            continue
                        }
                        if (endUs != null && pts >= endUs) {
                            // Other tracks may still have samples before the boundary.
                            if (index != video || pts == endUs) source.unselectTrack(index)
                            else source.advance()
                            continue
                        }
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
                        val origin = timeline.originUs(pts, index == video, sync)
                        val part = if (origin == splitUs) requireNotNull(right) else left
                        info.set(0, size, pts - origin, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        part.write(index, buffer, info)
                        source.advance()
                    }
                    if (!timeline.hasFirstVideo || (right != null && !timeline.hasSecondVideo))
                        throw IOException("Incomplete video interval")
                    left.stop()
                    right?.stop()
                }
            }
            checkpoint()
            RecordingTime.restore(input, first, if (trim != null) startUs.coerceAtLeast(0) else 0)
            if (second != null) RecordingTime.restore(input, second, splitUs)
            return if (trim != null) LocalVideo.Result.Trimmed(startUs.coerceAtLeast(0), endUs ?: durationUs)
            else LocalVideo.Result.Split(splitUs)
        } finally {
            source.release()
        }
    }

    /** Consecutive intervals whose written parts stay within [maxBytes], cut only at keyframes. */
    fun plan(input: FileDescriptor, maxBytes: Long, checkpoint: () -> Unit): List<VideoCut.Trim> {
        val probe = MediaExtractor()
        try {
            probe.setDataSource(input)
            var video = -1
            for (index in 0 until probe.trackCount) {
                val mime = probe.getTrackFormat(index).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) video = index else if (!mime.startsWith("audio/")) continue
                probe.selectTrack(index)
            }
            val limit = maxBytes - PartPlanner.PART_BYTES
            // The descriptor stays open: this stream does not own it.
            VideoIndex.plan(FileInputStream(input).channel, limit, checkpoint)
                ?.takeIf { cuts -> cuts.all { it.endUs == null || nextKeyframe(input, video, it.endUs, checkpoint) == it.endUs } }
                ?.let { return it }
            val planner = PartPlanner(limit)
            while (probe.sampleTrackIndex >= 0) {
                checkpoint()
                planner.add(probe.sampleTime, probe.sampleTrackIndex == video,
                    probe.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0, probe.sampleSize)
                probe.advance()
            }
            return planner.finish()
        } finally {
            probe.release()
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

/** Greedy cuts at the last keyframe that keeps each part within [limit] bytes. */
internal class PartPlanner(private val limit: Long) {
    private val parts = ArrayList<VideoCut.Trim>()
    private var startUs = 0L
    private var partBytes = 0L
    private var gopUs = -1L
    private var gopBytes = 0L

    fun add(pts: Long, video: Boolean, sync: Boolean, size: Long) {
        if (video) {
            if (sync) {
                if (gopUs >= 0) closeGop()
                gopUs = pts
            } else if (pts < gopUs) throw IOException("Unsupported video boundary")
        }
        gopBytes += size + SAMPLE_BYTES
    }

    fun finish(): List<VideoCut.Trim> {
        if (gopUs < 0) throw IOException("No video frames")
        closeGop()
        parts.add(VideoCut.Trim(startUs, null))
        return parts
    }

    private fun closeGop() {
        if (gopBytes > limit) throw IOException("Keyframe interval exceeds the part size")
        if (partBytes + gopBytes > limit) {
            parts.add(VideoCut.Trim(startUs, gopUs))
            startUs = gopUs
            partBytes = 0
        }
        partBytes += gopBytes
        gopBytes = 0
    }

    companion object {
        // Upper bounds for the index: one entry in each sample table, and headers with audio that
        // is stored slightly ahead of its keyframe.
        const val SAMPLE_BYTES = 32L
        const val PART_BYTES = 4L * 1024 * 1024
    }
}

/** Route by presentation time, not by the order audio and video arrive at the muxer. */
internal class SplitTimeline(private val startUs: Long, private val splitUs: Long) {
    var hasFirstVideo = false
        private set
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
