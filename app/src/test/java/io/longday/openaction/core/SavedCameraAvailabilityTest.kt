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

    @Test fun onlyStreamingNeedsALiveDevice() {
        for (state in Availability.entries) {
            assertEquals(Tiles(state == Availability.IN_RANGE, true, true), cameraActions(true, true, true, state))
            assertEquals(Tiles(false, true, false), cameraActions(false, false, true, state))
            assertEquals(Tiles(false, false, true), cameraActions(true, false, false, state))
        }
    }

    @Test fun inconclusiveStatesHaveNoWarningIcon() {
        for (state in Availability.entries) assertEquals(StatusIcon.IN_RANGE, statusIcon(false, state))
        assertEquals(StatusIcon.IN_RANGE, statusIcon(true, Availability.IN_RANGE))
        assertEquals(StatusIcon.NONE, statusIcon(true, Availability.UNKNOWN))
        assertEquals(StatusIcon.NONE, statusIcon(true, Availability.SEARCHING))
        assertEquals(StatusIcon.OUT_OF_RANGE, statusIcon(true, Availability.NOT_FOUND))
    }

    @Test fun tapsWhileSearchingDoNotSuggestARescan() {
        assertEquals(TapOutcome.SEARCHING, tapOutcome(Availability.SEARCHING))
        assertEquals(TapOutcome.CONNECT, tapOutcome(Availability.IN_RANGE))
        assertEquals(TapOutcome.EXPLAIN, tapOutcome(Availability.UNKNOWN))
        assertEquals(TapOutcome.EXPLAIN, tapOutcome(Availability.NOT_FOUND))
    }
}
