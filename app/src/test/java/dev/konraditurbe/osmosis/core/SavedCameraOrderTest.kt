package dev.konraditurbe.osmosis.core

import dev.konraditurbe.osmosis.rsdk.CameraReadings.Reading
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
