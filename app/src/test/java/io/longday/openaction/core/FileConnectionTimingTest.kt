package io.longday.openaction.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileConnectionTimingTest {
    @Test fun stepResetsOnTransitionWithoutRewindingOverallProgress() {
        val run = FileConnectionTiming("camera", FileStep.CHANNEL, 100)
        val history = mapOf(
            FileStep.CHANNEL to StepTimes(500, 2_000, 2),
            FileStep.FILES to StepTimes(3_000, 3_000, 1),
        )
        assertNull(run.stepProgress(200, emptyMap()))
        assertEquals(50, run.stepProgress(600, history))
        assertEquals(95, run.stepProgress(1_700, history))
        assertEquals(23, run.progress(1_700, history))
        run.advance(FileStep.FILES, 1_700)
        assertEquals(0, run.stepProgress(1_700, history))
        assertEquals(25, run.progress(1_700, history))
        assertEquals(50, run.stepProgress(3_200, history))
        assertEquals(62, run.progress(3_200, history))
    }

    @Test fun overallBarWeightsEachStageAndDoesNotFinishOnAnEstimate() {
        val history = mapOf(
            FileStep.WIFI to StepTimes(1_000, 4_000, 2),
            FileStep.CHANNEL to StepTimes(1_000, 1_000, 1),
            FileStep.FILES to StepTimes(1_000, 1_000, 1),
        )
        val run = FileConnectionTiming("camera", FileStep.WIFI, 100)
        assertEquals(0, run.progress(100, history))
        assertEquals(25, run.progress(1_100, history))
        assertEquals(47, run.progress(5_100, history))
        run.advance(FileStep.CHANNEL, 5_200)
        assertEquals(50, run.progress(5_200, history))
        assertEquals(33, run.progress(5_200, emptyMap()))
        run.advance(FileStep.FILES, 5_700)
        assertEquals(75, run.progress(5_700, history))
        assertEquals(98, run.progress(10_000, history))
        assertEquals(66, run.progress(10_000, emptyMap()))
    }

    @Test fun finishedStepsFreezeWhileCurrentAndTotalKeepRunning() {
        val run = FileConnectionTiming("camera", FileStep.SEARCH, 500)
        assertNull(run.elapsed(FileStep.WIFI, 520))
        run.advance(FileStep.BLUETOOTH, 800)
        run.advance(FileStep.PAIR, 900)
        run.advance(FileStep.ACCESS_POINT, 1_200)
        run.advance(FileStep.WIFI, 4_200)
        run.advance(FileStep.WIFI, 5_500)
        run.advance(FileStep.PAIR, 5_700)
        assertEquals(300L, run.elapsed(FileStep.SEARCH, 6_000))
        assertEquals(3_000L, run.elapsed(FileStep.ACCESS_POINT, 6_000))
        assertEquals(1_800L, run.elapsed(FileStep.WIFI, 6_000))
        assertEquals(5_500L, run.elapsed(FileStep.TOTAL, 6_000))
        run.advance(FileStep.CHANNEL, 6_200)
        run.advance(FileStep.FILES, 7_200)
        val times = run.result(8_200, emptyMap())
        assertEquals(2_000L, times.getValue(FileStep.WIFI).last)
        assertEquals(1_000L, times.getValue(FileStep.FILES).last)
        assertEquals(7_700L, times.getValue(FileStep.TOTAL).last)
    }

    @Test fun wifiRetryUpdatesMeasuredStepsButNotFullConnectionHistory() {
        val retry = FileConnectionTiming("camera", FileStep.WIFI, 0)
        retry.advance(FileStep.CHANNEL, 6_000)
        retry.advance(FileStep.FILES, 13_000)
        val full = StepTimes(24_000, 49_000, 2)
        val times = retry.result(17_000, mapOf(FileStep.TOTAL to full))
        assertEquals(full, times[FileStep.TOTAL])
        assertNull(retry.result(17_000, emptyMap())[FileStep.TOTAL])
        assertEquals(StepTimes(6_000, 6_000, 1), times[FileStep.WIFI])
        assertEquals(7_000L, times.getValue(FileStep.CHANNEL).last)
        assertEquals(4_000L, times.getValue(FileStep.FILES).last)
    }

    @Test fun exportCountsFilesInItsLastStepAndHasItsOwnTotal() {
        val run = FileConnectionTiming("camera", FileStep.SEARCH, 0, FileStep.LISTING)
        run.advance(FileStep.FILES, 1_000)
        val unfinished = run.result(1_500, emptyMap())
        assertNull(unfinished[FileStep.TOTAL])
        assertEquals(500L, unfinished.getValue(FileStep.FILES).last)
        run.advance(FileStep.LISTING, 2_000)
        assertNull(run.stepProgress(3_000, emptyMap()))
        run.share = .5f
        assertEquals(50, run.stepProgress(3_000, emptyMap()))
        val history = FileStep.entries.associateWith { StepTimes(1_000, 1_000, 1) }
        assertEquals(93, run.progress(2_000, history))
        val times = run.result(6_000, emptyMap())
        assertEquals(4_000L, times.getValue(FileStep.LISTING).last)
        assertEquals(6_000L, times.getValue(FileStep.TOTAL).last)
    }

    @Test fun skippedStepsDoNotDistortPreviousOrAverage() {
        val a = FileConnectionTiming("camera", FileStep.SEARCH, 0)
        a.advance(FileStep.WIFI, 500)
        a.advance(FileStep.CHANNEL, 3_500)
        a.advance(FileStep.FILES, 4_000)
        val first = a.result(5_000, emptyMap())
        val b = FileConnectionTiming("camera", FileStep.BLUETOOTH, 100)
        b.advance(FileStep.WIFI, 300)
        b.advance(FileStep.CHANNEL, 1_300)
        b.advance(FileStep.FILES, 1_600)
        val second = b.result(2_100, first)
        assertEquals(3_000L, first.getValue(FileStep.WIFI).last)
        assertEquals(1_000L, second.getValue(FileStep.WIFI).last)
        assertEquals(2_000L, second.getValue(FileStep.WIFI).average)
        assertEquals(3_500L, second.getValue(FileStep.TOTAL).average)
        assertEquals(StepTimes(500, 500, 1), second[FileStep.SEARCH])
        assertNull(second[FileStep.PAIR])
    }
}
