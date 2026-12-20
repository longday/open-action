package dev.konraditurbe.osmosis.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityHintsTest {
    @Test
    fun `messages name only unavailable features including on rebadges and unknown cameras`() {
        val both = setOf(Limit.LIVESTREAM, Limit.GPS_SYNC)
        val cases = listOf(
            CameraModel.resolve(0x0018, null) to emptySet<Limit>(),
            CameraModel.resolve(0x0012, null) to setOf(Limit.GPS_SYNC),
            CameraModel.resolve(0x0017, null) to setOf(Limit.LIVESTREAM),
            CameraModel.resolve(CameraModel.ID_OSMO_NANO, null) to both,
            CameraModel.resolve(CameraModel.ID_MAVIC_3, null) to both,
            CameraModel.DEFAULT to both,
            CameraModel.resolve(CameraModel.ID_OSMO_NANO, null, Brand.XTRA) to both,
            CameraModel.resolve(0x0015, null, Brand.XTRA) to setOf(Limit.GPS_SYNC),
        )
        for ((model, expected) in cases) {
            assertEquals(model.name, expected, CapabilityHints.unavailable(model))
        }
    }

    @Test
    fun `limits agree with the tile capability flags for every known model and Xtra variant`() {
        val xtra = listOf(0x0014, 0x0015, CameraModel.ID_OSMO_NANO, 0x0020).map {
            CameraModel.resolve(it, null, Brand.XTRA)
        }
        for (model in CameraModel.known + xtra) {
            val limits = CapabilityHints.unavailable(model)
            assertEquals(model.name, !model.gpsSync, Limit.GPS_SYNC in limits)
            assertEquals(model.name, !model.livestream, Limit.LIVESTREAM in limits)
        }
    }

    @Test
    fun `GPS dialog lists exactly the supported models in table order`() {
        val names = CapabilityHints.gpsModelNames()
        assertEquals(CameraModel.known.filter { it.gpsSync }.map { it.name }, names)
        assertTrue("Osmo Action 6" in names)
        assertFalse("Osmo Nano" in names)
        assertFalse(names.any { it.startsWith("Xtra") })
    }
}
