package dev.konraditurbe.osmosis.rsdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GpsCadenceTest {
    @Test fun disabledDoesNotScheduleLocation() {
        assertNull(GpsCadence.fromStored(0).intervalMs)
    }

    @Test fun intervalsRepresentUpperBounds() {
        assertEquals(1_000L, GpsCadence.fromStored(1).intervalMs)
        assertEquals(200L, GpsCadence.fromStored(5).intervalMs)
        assertEquals(100L, GpsCadence.fromStored(10).intervalMs)
    }

    @Test fun invalidPreferencesFallBackToOneHertz() {
        for (value in listOf(-1, 2, 100, Int.MAX_VALUE)) {
            assertEquals(GpsCadence.ONE, GpsCadence.fromStored(value))
        }
    }
}
