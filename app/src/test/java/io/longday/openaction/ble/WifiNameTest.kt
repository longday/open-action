package io.longday.openaction.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiNameTest {
    @Test
    fun acceptsOnlyNamesThatEveryDeviceShows() {
        for (name in listOf("A6", "Osmo-Action_6", "a".repeat(32))) assertTrue(name, WifiName.valid(name))
        for (name in listOf("", "a".repeat(33), "My camera", "Камера", "a|b", "a\n")) assertFalse(name, WifiName.valid(name))
    }

    @Test
    fun readsTheNameOnlyFromAWholeSuccessfulReply() {
        assertEquals("A6", WifiName.read(byteArrayOf(0, 2, 'A'.code.toByte(), '6'.code.toByte())))
        assertNull(WifiName.read(byteArrayOf(0xE4.toByte())))
        assertNull(WifiName.read(byteArrayOf(1, 1, 'A'.code.toByte())))
        assertNull(WifiName.read(byteArrayOf(0, 3, 'A'.code.toByte(), '6'.code.toByte())))
    }
}
