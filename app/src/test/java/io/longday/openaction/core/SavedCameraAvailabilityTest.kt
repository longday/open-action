package io.longday.openaction.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SavedCameraAvailabilityTest {
    @Test fun onlyCompletedScansCanReportAnUnseenCameraMissing() {
        for (phase in ScanPhase.entries) assertEquals(Availability.IN_RANGE, availability(true, phase))
        assertEquals(Availability.UNKNOWN, availability(false, ScanPhase.NOT_STARTED))
        assertEquals(Availability.SEARCHING, availability(false, ScanPhase.RUNNING))
        assertEquals(Availability.NOT_FOUND, availability(false, ScanPhase.COMPLETED))
    }
}
