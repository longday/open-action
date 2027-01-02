package io.longday.openaction.rsdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeScheduleTest {
    private val schedule = NoticeSchedule()
    private val shown = mutableListOf<Long>()
    private val settings = NoticeSettings(true, 10)

    private fun tick(now: Long, report: Long? = now, with: NoticeSettings = settings) =
        schedule.update(now, report, with) { shown.add(now) }

    @Test fun repeatsAtTheIntervalWhateverThePaceOfReports() {
        for (now in 0L..25_000L step 500) assertTrue(tick(now))
        assertEquals(listOf(0L, 10_000L, 20_000L), shown)
    }

    @Test fun repeatsEverySecondWithReportsALittleEarly() {
        for (now in listOf(0L, 990L, 1_500L, 1_985L, 3_010L)) tick(now, with = NoticeSettings(true, 1))
        assertEquals(listOf(0L, 990L, 1_985L, 3_010L), shown)
    }

    @Test fun aLateReportNeitherEndsNorRepeatsTheNotification() {
        tick(0L)
        assertTrue(tick(5_000L, report = 0L))
        tick(6_000L)
        tick(12_000L, report = 6_000L)
        assertEquals(listOf(0L), shown)
        tick(12_500L)
        assertEquals(listOf(0L, 12_500L), shown)
    }

    @Test fun aNewRecordingIsAnnouncedAtOnce() {
        tick(0L)
        assertFalse(tick(1_000L, report = null))
        tick(2_000L)
        assertFalse(tick(3_000L, with = settings.copy(enabled = false)))
        assertEquals(listOf(0L, 2_000L), shown)
    }

    @Test fun acceptsOnlyPositiveWholeIntervals() {
        for (bad in listOf("", "0", "-1", "1.5", "2147483648")) assertNull(NoticeSettings.parse(true, bad))
        assertEquals(NoticeSettings(true, 30), NoticeSettings.parse(true, "30"))
    }
}
