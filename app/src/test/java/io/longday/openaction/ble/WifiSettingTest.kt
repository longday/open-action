package io.longday.openaction.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiSettingTest {
    @Test
    fun acceptsOnlyNamesThatEveryDeviceShows() {
        for (name in listOf("A6", "Osmo-Action_6", "a".repeat(32))) assertTrue(name, WifiSetting.NAME.valid(name))
        for (name in listOf("", "a".repeat(33), "My camera", "Камера", "a|b", "a\n")) assertFalse(name, WifiSetting.NAME.valid(name))
    }

    @Test
    fun passwordNeedsTheLengthThatWpaAccepts() {
        assertFalse(WifiSetting.PASSWORD.valid("a".repeat(7)))
        assertTrue(WifiSetting.PASSWORD.valid("a".repeat(8)))
        assertTrue(WifiSetting.PASSWORD.valid("a".repeat(32)))
        assertFalse(WifiSetting.PASSWORD.valid("a".repeat(33)))
        assertFalse(WifiSetting.PASSWORD.valid("пароль-1"))
    }

    @Test
    fun readsTheNameOnlyFromAWholeSuccessfulReply() {
        assertEquals("A6", WifiSetting.read(byteArrayOf(0, 2, 'A'.code.toByte(), '6'.code.toByte())))
        assertNull(WifiSetting.read(byteArrayOf(0xE4.toByte())))
        assertNull(WifiSetting.read(byteArrayOf(1, 1, 'A'.code.toByte())))
        assertNull(WifiSetting.read(byteArrayOf(0, 3, 'A'.code.toByte(), '6'.code.toByte())))
    }
}
