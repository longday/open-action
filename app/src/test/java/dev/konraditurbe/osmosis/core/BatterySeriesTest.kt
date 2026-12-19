package dev.konraditurbe.osmosis.core

import org.junit.Assert.*
import org.junit.Test

class BatterySeriesTest {
    @Test fun cameraKeysAreCanonicalAndSeparateFromPhone() {
        assertEquals(BatterySeries.camera("ab:cd"), BatterySeries.camera("AB:CD"))
        assertNotEquals(BatterySeries.camera("ab:cd"), BatterySeries.camera("ab:ce"))
        assertNotEquals(BatterySeries.camera("phone"), BatterySeries.PHONE)
    }
    @Test fun samplingBucketsDeduplicateWithinTenSeconds() {
        assertEquals(BatterySeries.slot(20_000), BatterySeries.slot(29_999))
        assertNotEquals(BatterySeries.slot(29_999), BatterySeries.slot(30_000))
    }
    @Test fun selectableWindowsClipToActualMeasurementTimes() {
        val end = BatterySeries.RETENTION + 100_000
        BatterySeries.windows.forEach { window ->
            val start = end - window
            val good = BatterySeries.Point(start + 1, 40)
            val result = BatterySeries.chart(sequenceOf(BatterySeries.Point(start - 1, 99), good,
                BatterySeries.Point(end + 1, 99)), end, window)
            assertEquals(listOf(listOf(good)), result)
        }
    }
    @Test fun disconnectionAndMissingUpdatesBreakTheLine() {
        val a = BatterySeries.Point(30_001, 65)
        val b = BatterySeries.Point(30_008, 63)
        val c = BatterySeries.Point(65_009, 0)
        val rows = sequenceOf(a, BatterySeries.Point(30_005, null), b, c)
        assertEquals(listOf(listOf(a), listOf(b), listOf(c)), BatterySeries.chart(rows, 70_000, 60_000))
    }
    @Test fun smallChartBucketsDoNotInventTimestampsOrBatteryLevels() {
        val a = BatterySeries.Point(10_010, 100)
        val b = BatterySeries.Point(10_020, 98)
        val c = BatterySeries.Point(30_010, 77)
        val rows = sequenceOf(a, b, BatterySeries.Point(24_000, 101), c)
        assertEquals(listOf(listOf(b,c)), BatterySeries.chart(rows, 40_000, 40_000, columns = 2))
    }
}
