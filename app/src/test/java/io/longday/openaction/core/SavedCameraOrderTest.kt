package io.longday.openaction.core

import io.longday.openaction.rsdk.CameraReadings.Reading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedCameraOrderTest {
    private val a = SavedCameras.Entry("A", "One", 1)
    private val b = SavedCameras.Entry("B", "Two", 2)
    private val c = SavedCameras.Entry("C", "Three", 3)

    @Test fun lastConnectionDistinguishesLegacyMeasurementsFromConfirmedSessions() {
        val readings = listOf(Reading("85", 100), Reading("4K", 200))
        assertNull(SavedCameras.connectionTime(0, 0, emptyList()))
        assertNull(SavedCameras.connectionTime(0, 150, readings))
        assertEquals(250L, SavedCameras.connectionTime(0, 250, readings))
        assertEquals(175L, SavedCameras.connectionTime(175, 150, readings))
        assertEquals(220L, SavedCameras.connectionTime(175, 220, readings))
    }

    @Test fun aMissedClockAnswerWarnsOnlyWithoutARecentConfirmation() {
        val day = 24 * 60 * 60_000L
        assertNull(SavedCameras.clock(0, 0))
        assertEquals(SavedCameras.Clock(2 * day, false), SavedCameras.clock(0, 2 * day))
        assertEquals(SavedCameras.Clock(2 * day, true), SavedCameras.clock(2 * day, 3 * day))
        assertEquals(SavedCameras.Clock(3 * day + 1, false), SavedCameras.clock(2 * day, 3 * day + 1))
        assertEquals(SavedCameras.Clock(4 * day, true), SavedCameras.clock(4 * day, 3 * day))
    }

    @Test fun preferencesKeepStableOrderAndAppendNewCameras() {
        assertEquals(listOf(b, a, c), SavedCameraOrder.apply(listOf(a, b, c), "B,deleted,A,B"))
        assertEquals(listOf(a, b), SavedCameraOrder.apply(listOf(a, b), ""))
    }

    @Test fun moveHasNoWraparoundAndRejectsMissingItems() {
        val ids = listOf("A", "B", "C")
        assertEquals(listOf("B", "A", "C"), SavedCameraOrder.move(ids, "B", -1))
        assertEquals(listOf("A", "C", "B"), SavedCameraOrder.move(ids, "B", 1))
        assertNull(SavedCameraOrder.move(ids, "A", -1))
        assertNull(SavedCameraOrder.move(ids, "C", 1))
        assertNull(SavedCameraOrder.move(ids, "missing", 1))
    }
}
