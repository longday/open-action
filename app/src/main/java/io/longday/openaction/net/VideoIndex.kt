package io.longday.openaction.net

import java.nio.channels.FileChannel

/** One track's sample tables, read in decoding order. */
internal class SampleTable(
    val video: Boolean, private val scale: Int,
    private val sizes: DjiLocationCopy.Box, private val times: DjiLocationCopy.Box,
    private val shifts: DjiLocationCopy.Box?, private val syncs: DjiLocationCopy.Box?,
) {
    private val count = sizes.int(8)
    private var index = -1
    private var ticks = 0L
    private var time = Run(times)
    private var shift = shifts?.let(::Run)
    private var nextSync = 0
    var timeUs = 0L
        private set
    var sync = false
        private set
    var size = 0L
        private set

    /** Pairs of a sample count and a value. */
    private class Run(private val box: DjiLocationCopy.Box) {
        private var entry = -1
        private var left = 0
        var value = 0
            private set

        fun next() {
            while (left == 0) {
                entry++
                DjiLocationCopy.valid(entry < box.int(4))
                left = box.int(8 + entry * 8)
                DjiLocationCopy.valid(left >= 0)
                value = box.int(12 + entry * 8)
            }
            left--
        }
    }

    /** False after the last sample. */
    fun next(): Boolean {
        if (index >= 0) ticks += time.value
        if (++index >= count) return false
        time.next()
        shift?.next()
        timeUs = (ticks + (shift?.value ?: 0)) * 1_000_000 / scale
        size = (if (sizes.int(4) == 0) sizes.int(12 + index * 4) else sizes.int(4)).toLong()
        DjiLocationCopy.valid(size > 0)
        sync = syncs == null || nextSync < syncs.int(4) && syncs.int(8 + nextSync * 4) == index + 1
        if (sync) nextSync++
        return true
    }
}

/** Finds where to cut a video from its index alone. MediaExtractor reads all of its media for that. */
internal object VideoIndex {
    /** Null when the layout is not supported. */
    fun plan(input: FileChannel, limit: Long, checkpoint: () -> Unit): List<VideoCut.Trim>? = try {
        val tracks = DjiLocationCopy.sampleTables(input, checkpoint)
        DjiLocationCopy.valid(tracks.count { it.video } == 1)
        val planner = PartPlanner(limit)
        val left = tracks.filterTo(ArrayList()) { it.next() }
        while (left.isNotEmpty()) {
            // The order of MediaExtractor: the earliest sample, then the first track.
            val track = left.minBy { it.timeUs }
            planner.add(track.timeUs, track.video, track.sync, track.size)
            if (!track.next()) left.remove(track)
        }
        planner.finish()
    } catch (_: UnsupportedVideoMetadata) {
        null
    }
}
