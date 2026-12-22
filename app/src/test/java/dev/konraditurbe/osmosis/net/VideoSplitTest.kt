package dev.konraditurbe.osmosis.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class VideoSplitTest {
    // Independent seeks observed on Action 6 footage: the video has a GOP of 1.001 s,
    // while every AAC packet is seekable. Only the packets around the marks matter here.
    private fun firstAudioUs(markUs: Long): Long {
        val keyframes = longArrayOf(0, 4_004_000, 5_005_000, 6_006_000)
        val audio = longArrayOf(0, 4_992_000, 5_013_333, 5_034_667, 5_482_667, 5_504_000)
        var videoUs = 0L
        var audioUs = 0L
        val selected = BooleanArray(2)
        val origin = selectAtVideoSync(
            video = 1, markUs = markUs, trackCount = 2, include = { true },
            select = { selected[it] = true },
            seekPrevious = { target ->
                if (selected[1]) videoUs = keyframes.last { it <= target }
                if (selected[0]) audioUs = audio.last { it <= target }
            },
            sampleTime = { if (selected[0]) minOf(audioUs, videoUs) else videoUs },
        ) ?: 0L
        check(selected.all { it })
        return audio.first { it >= audioUs && it >= origin } - origin
    }

    @Test fun betweenKeyframesKeepsSoundFromTheVideoStartNotTheLaterMark() {
        assertEquals(8_333L, firstAudioUs(5_500_000))
    }

    @Test fun exactKeyframeKeepsTheSourceAudioOffset() {
        assertEquals(8_333L, firstAudioUs(5_005_000))
    }

    @Test fun trimFromZeroKeepsTheFirstAudioPacket() {
        assertEquals(0L, firstAudioUs(0))
    }

    @Test fun trimAllowsAnOpenEndButNotAnEmptyOrReversedRange() {
        val end = 6_000_000L
        assertEquals(true, VideoCut.Trim(0, end).valid(end))
        assertEquals(true, VideoCut.Trim(end - 1, null).valid(end))
        for (trim in listOf(VideoCut.Trim(-1, null), VideoCut.Trim(end, null), VideoCut.Trim(2, 2),
            VideoCut.Trim(3, 2), VideoCut.Trim(0, end + 1))) {
            assertEquals(false, trim.valid(end))
        }
    }
    @Test fun requiresInteriorPositionAndFollowingSync() {
        val end = 5_000_000L
        for (position in listOf(Long.MIN_VALUE, -1L, 0L, end, Long.MAX_VALUE)) {
            assertNull(VideoSplit.findSplitUs(position, end) { error("Not a seekable position") })
        }
        assertNull(VideoSplit.findSplitUs(1_000_000, end) { null })
        assertNull(VideoSplit.findSplitUs(1_000_000, end) { it - 1 })
        assertNull(VideoSplit.findSplitUs(1_000_000, end) { end })
        assertEquals(1_000_000L, VideoSplit.findSplitUs(1_000_000, end) { it })
        assertEquals(1_001_000L, VideoSplit.findSplitUs(1_000_000, end) { it + 1_000 })
    }

    @Test fun audioAndVideoShareOriginsEvenWhenAudioCrossesFirst() {
        val timeline = SplitTimeline(-10_000, 1_000_000)
        val left = mutableListOf<Long>()
        val right = mutableListOf<Long>()
        fun route(pts: Long, video: Boolean, sync: Boolean = true) {
            val origin = timeline.originUs(pts, video, sync)
            (if (origin == 1_000_000L) right else left).add(pts - origin)
        }
        route(-10_000, false)
        route(0, true)
        route(990_000, false)
        route(1_011_333, false)
        route(975_000, true, false)
        route(1_000_000, true)
        route(1_075_000, true, false)
        route(1_025_000, true, false)
        assertEquals(listOf(0L, 10_000L, 1_000_000L, 985_000L), left)
        assertEquals(listOf(11_333L, 0L, 75_000L, 25_000L), right)
    }

    @Test fun lateAudioStillGoesToItsOwnPart() {
        val timeline = SplitTimeline(0, 1_000_000)
        timeline.originUs(0, video = true, sync = true)
        timeline.originUs(1_000_000, video = true, sync = true)
        assertEquals(0L, timeline.originUs(999_999, video = false, sync = true))
        assertEquals(1_000_000L, timeline.originUs(1_000_000, video = false, sync = true))
    }

    @Test fun refusesUndecodableSecondPart() {
        val timeline = SplitTimeline(0, 1_000_000)
        timeline.originUs(0, video = true, sync = true)
        assertThrows(IOException::class.java) { timeline.originUs(1_000_000, video = true, sync = false) }
        assertThrows(IOException::class.java) { timeline.originUs(1_000_001, video = true, sync = true) }
    }

    @Test fun boundsSampleSizesBeforeNarrowing() {
        assertEquals(9_000_000, VideoSplit.sampleSize(9_000_000))
        for (bytes in listOf(-1L, 0L, 1L shl 32, Long.MAX_VALUE)) {
            assertThrows(IOException::class.java) { VideoSplit.sampleSize(bytes) }
        }
    }
}
