package io.longday.openaction.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class PartPlannerTest {
    private val cost = PartPlanner.SAMPLE_BYTES

    /** One frame per second, each closing its own GOP and occupying exactly [bytes] of a part. */
    private fun cuts(limit: Long, vararg bytes: Long): List<Long?> {
        val planner = PartPlanner(limit)
        bytes.forEachIndexed { index, size -> planner.add(index * 1_000_000L, video = true, sync = true, size - cost) }
        return planner.finish().map { it.endUs }
    }

    @Test fun fitsWithoutCutting() = assertEquals(listOf(null), cuts(1000, 400, 600))

    @Test fun cutsAtTheLastKeyframeThatKeepsThePartWithinTheLimit() {
        assertEquals(listOf(2_000_000L, 4_000_000L, null), cuts(1000, 500, 500, 600, 400, 1))
        assertEquals(listOf(1_000_000L, 2_000_000L, null), cuts(1000, 500, 501, 500))
    }

    @Test fun partsAreContiguousFromTheStart() {
        val planner = PartPlanner(1000)
        repeat(5) { planner.add(it * 1_000_000L, video = true, sync = true, 600) }
        val parts = planner.finish()
        assertEquals(0L, parts.first().startUs)
        parts.zipWithNext { a, b -> assertEquals(a.endUs, b.startUs) }
    }

    @Test fun framesBetweenKeyframesAndAudioCountTowardsTheirPart() {
        val planner = PartPlanner(1000)
        planner.add(0, video = true, sync = true, 300)
        planner.add(100_000, video = false, sync = true, 300)
        planner.add(1_000_000, video = true, sync = true, 300)
        planner.add(1_500_000, video = true, sync = false, 300)
        assertEquals(listOf(1_000_000L, null), planner.finish().map { it.endUs })
    }

    @Test fun refusesAKeyframeIntervalLargerThanTheLimit() {
        assertThrows(IOException::class.java) { cuts(1000, 1001) }
        assertThrows(IOException::class.java) { cuts(1000, 400, 1001, 400) }
    }

    @Test fun refusesFramesThatWouldBeLostAtACut() {
        val planner = PartPlanner(1000)
        planner.add(0, video = true, sync = true, 1)
        planner.add(2_000_000, video = true, sync = true, 1)
        assertThrows(IOException::class.java) { planner.add(1_900_000, video = true, sync = false, 1) }
    }
}
