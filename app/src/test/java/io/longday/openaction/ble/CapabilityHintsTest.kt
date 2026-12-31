package io.longday.openaction.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityHintsTest {
    @Test
    fun `GPS dialog lists exactly the supported models in table order`() {
        val names = CapabilityHints.gpsModelNames()
        assertEquals(CameraModel.known.filter { it.gpsSync }.map { it.name }, names)
        assertTrue("Osmo Action 6" in names)
        assertFalse("Osmo Nano" in names)
        assertFalse(names.any { it.startsWith("Xtra") })
    }
}
