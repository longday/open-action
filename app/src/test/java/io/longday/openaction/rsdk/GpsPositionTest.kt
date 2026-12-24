package io.longday.openaction.rsdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GpsPositionTest {
    @Test fun delayedFirstStatusAfterIdleIsNotAMidClipReconnect() {
        val track = RecordingPosition()
        val fix = GpsPosition(0.0, 0.0, 4f, 5000)
        track.observe(false, 0)
        track.observe(true, 3)
        track.sent(fix)
        assertEquals(0, track.distanceMetres())
        track.reset()
        track.observe(true, 21)
        track.sent(fix)
        assertNull(track.distanceMetres())
        assertEquals(fix, track.latest)
    }

    @Test fun distanceIsDisplacementAndAFailedWriteDoesNotMoveTheStart() {
        val track = RecordingPosition()
        val start = GpsPosition(0.0, 179.9995, 5f, 1000)
        track.observe(true, 0)
        track.sent(null)
        track.sent(start)
        assertEquals(0, track.distanceMetres())
        track.observe(true, 2)
        track.sent(GpsPosition(0.0, -179.9995, 5f, 3000))
        assertEquals(111, track.distanceMetres())
        track.sent(null)
        assertNull(track.distanceMetres())
        track.sent(start)
        assertEquals(0, track.distanceMetres())
        track.observe(false, 0)
        assertNull(track.latest)
        track.observe(true, 1)
        track.sent(GpsPosition(15.0, 16.0, 3f, 5000))
        assertEquals(0, track.distanceMetres())
    }

    @Test fun joiningMidClipHasNoOriginUntilCameraStartsAnotherClip() {
        val track = RecordingPosition()
        val fix = GpsPosition(32.0, 47.0, 2f, 1000)
        track.observe(true, 21)
        track.sent(fix)
        assertNull(track.distanceMetres())
        track.observe(true, 0)
        track.sent(fix)
        assertEquals(0, track.distanceMetres())
        track.sent(GpsPosition(32.001, 47.0, 2f, 2000))
        assertEquals(111, track.distanceMetres())
    }

    @Test fun usesSignedPacketUnitsWithoutSwappingLatitudeAndLongitude() {
        val fix = GpsPosition(-12.34567896, 170.00123454, 4.1256f, 15_000L)
        assertEquals(-123456790, fix.lat1e7)
        assertEquals(1700012345, fix.lon1e7)
        assertEquals(4126, fix.accuracyMm)
    }

    @Test fun fixAgeDoesNotRestartWithRepeatedWritesAndUnknownAccuracyIsNotOneMetre() {
        val fix = GpsPosition(0.0, 0.0, null, 20_000L)
        assertNull(fix.accuracyMm)
        assertNull(fix.ageSeconds(19_999L))
        assertEquals(1L, fix.ageSeconds(21_999L))
        assertEquals(30L, fix.ageSeconds(50_000L))
        assertNull(fix.ageSeconds(50_001L))
    }
}
