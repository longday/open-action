package io.longday.openaction.rsdk

import org.junit.Assert.*
import org.junit.Test

class RecordingPulseTest {
    private val links = CameraLinks<Unit>()
    private val schedule = RecordingPulse()
    private val pulses = mutableListOf<Pair<Long, Int>>()
    private var cancelled = 0
    private val a = CameraLinks.Key("a", 1)
    private val b = CameraLinks.Key("b", 1)

    private fun report(key: CameraLinks.Key, now: Long, status: Int = 3) {
        links.get(key)?.observeNumeric(RsdkProtocol.CameraStatus(0, status, 0, 0, 1, 75), now)
    }

    private fun tick(now: Long, settings: PulseSettings = PulseSettings()) =
        schedule.update(now, links.latestRecordingMs(), settings, { pulses.add(now to it) }, { cancelled++ })

    @Test fun onlyConfirmedLiveLinksShareOneCadence() {
        links.open(a, Unit)
        report(a, 0)
        assertNull(tick(0))
        links.get(a)!!.markConnected()
        assertEquals(3000L, tick(0))
        links.open(b, Unit)
        links.get(b)!!.markConnected()
        report(b, 1000)
        tick(1000)
        report(a, 2000, 0)
        tick(2000)
        tick(3000)
        assertEquals(listOf(0L to 100, 3000L to 100), pulses)
        assertNull(tick(5001))
        assertNull(tick(6000))
        assertEquals(2, pulses.size)
    }

    @Test fun stopPreRecordUnknownAndOldGenerationDoNotPulse() {
        links.open(a, Unit)
        links.get(a)!!.markConnected()
        for (status in listOf(0, 1, 2, 5, 255)) {
            report(a, 10, status)
            assertNull(tick(10))
        }
        report(a, 12)
        tick(12)
        links.close(a)
        assertNull(tick(20))
        val next = CameraLinks.Key("a", 2)
        links.open(next, Unit)
        links.get(next)!!.markConnected()
        report(a, 21)
        assertNull(tick(21))
        report(next, 500)
        tick(500)
        assertEquals(listOf(12L to 100, 500L to 100), pulses)
        assertEquals(1, cancelled)
    }

    @Test fun changesCannotOverlapOrCauseCatchUpBursts() {
        links.open(a, Unit)
        links.get(a)!!.markConnected()
        report(a, 0)
        tick(0, PulseSettings(true, 1500, 3))
        val fast = PulseSettings(true, 80, 1)
        assertEquals(1500L, tick(1000, fast))
        tick(1500, fast)
        report(a, 3900)
        tick(3900, fast)
        assertNull(tick(3910, fast.copy(enabled = false)))
        assertEquals(1, cancelled)
        assertEquals(listOf(0L to 1500, 1500L to 80, 3900L to 80), pulses)
    }

    @Test fun lateReportDoesNotCutAPulseShort() {
        links.open(a, Unit)
        links.get(a)!!.markConnected()
        report(a, 0)
        tick(0)
        report(a, 2000)
        tick(3000)
        tick(5950)
        assertEquals(6000L, tick(5990))
        tick(6000)
        assertNull(tick(6001))
        assertEquals(0, cancelled)
        report(a, 6050)
        tick(6050)
        tick(6100)
        assertEquals(listOf(0L to 100, 3000L to 100, 6000L to 100, 6100L to 100), pulses)
        report(a, 6150, 0)
        tick(6150)
        assertEquals(1, cancelled)
    }

    @Test fun validateBothFieldsBeforeSaving() {
        for (bad in listOf("", "0", "-1", "2147483648", "1.5")) {
            assertNull(PulseSettings.parse(true, bad, "3"))
            assertNull(PulseSettings.parse(true, "100", bad))
        }
        assertNull(PulseSettings.parse(true, "3000", "3"))
        assertNull(PulseSettings.parse(true, "3001", "3"))
        assertEquals(PulseSettings(false, 2999, 3), PulseSettings.parse(false, "2999", "3"))
    }
}
