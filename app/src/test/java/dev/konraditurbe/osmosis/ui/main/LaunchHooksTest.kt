package dev.konraditurbe.osmosis.ui.main

import org.junit.Assert.*
import org.junit.Test

class LaunchHooksTest {
    private fun read(vararg values: Pair<String, Any>): LaunchHooks {
        val extras = mapOf(*values)
        return LaunchHooks.read(object : LaunchExtras {
            override fun string(key: String) = extras[key] as? String
            override fun bool(key: String) = extras[key] == true
            override fun int(key: String) = extras[key] as? Int ?: 0
        })
    }

    @Test fun shortcutsSuppressOffersButOnlyHooksDriveStartup() {
        assertFalse(read().special)
        assertFalse(read().hookDriving)
        val shortcut = read("shortcut_mac" to "AA:BB")
        assertTrue(shortcut.special)
        assertFalse(shortcut.hookDriving)
        for (key in listOf("wifi", "autoscan", "offload")) {
            val hooks = read(key to true)
            assertTrue(key, hooks.special)
            assertTrue(key, hooks.hookDriving)
        }
    }

    @Test fun wifiAndPageOverrides() {
        assertEquals("OsmoNano-C2D8", read().ssid)
        assertEquals("", read().pass)
        val custom = read("ssid" to "camera", "pass" to "secret", "pagesize" to 50)
        assertEquals("camera", custom.ssid)
        assertEquals("secret", custom.pass)
        assertEquals(50, custom.pageSize)
        assertNull(read("pagesize" to 0).pageSize)
        assertNull(read("pagesize" to -1).pageSize)
    }
}
