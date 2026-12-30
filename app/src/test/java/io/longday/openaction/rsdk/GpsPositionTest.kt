package io.longday.openaction.rsdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsPositionTest {
    @Test fun usesSignedPacketUnitsWithoutSwappingLatitudeAndLongitude() {
        val fix = GpsPosition(-12.34567896, 170.00123454, 4.1256f, 15_000L)
        assertEquals(-123456790, fix.lat1e7)
        assertEquals(1700012345, fix.lon1e7)
        assertEquals(4126, fix.accuracyMm)
    }

    @Test fun positionExpiresByTheAgeOfItsFixAndUnknownAccuracyStaysUnknown() {
        val fix = GpsPosition(0.0, 0.0, null, 20_000L)
        assertNull(fix.accuracyMm)
        assertFalse(fix.current(19_999L))
        assertTrue(fix.current(50_000L))
        assertFalse(fix.current(50_001L))
    }
}
