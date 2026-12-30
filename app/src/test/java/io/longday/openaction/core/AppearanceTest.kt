package io.longday.openaction.core

import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    @Test fun persistedModesRoundTripAndUnknownFallsBackToSystem() {
        for (choice in Appearance.entries) assertEquals(choice, Appearance.parse(choice.key))
        assertEquals(Appearance.SYSTEM, Appearance.parse(null))
        assertEquals(Appearance.SYSTEM, Appearance.parse("unrecognized"))
    }

    @Test fun onlySystemFollowsTheSystemBit() {
        assertTrue(Appearance.SYSTEM.dark(true))
        assertFalse(Appearance.SYSTEM.dark(false))
        for (system in listOf(true, false)) {
            assertTrue(Appearance.DARK.dark(system))
            assertFalse(Appearance.LIGHT.dark(system))
        }
    }

    @Test fun meaningfulDashboardLabelsMeetFourPointFiveContrastInEachTheme() {
        for (dark in listOf(true, false)) {
            val p = DashboardPalette.forMode(dark)
            val textPairs = listOf(p.background, p.panel, p.selected, p.recording).flatMap {
                listOf(p.ink to it, p.muted to it, p.warning to it)
            } + listOf(p.stale to p.background, p.stale to p.panel, p.shutter to p.shutterGap, p.shutterRing to p.shutterGap, p.onBlue to p.blue,
                p.onConnected to p.connected, p.blue to p.selected)
            textPairs.forEach { (fg, bg) ->
                val a = luminance(fg)
                val b = luminance(bg)
                val ratio = (maxOf(a, b) + .05) / (minOf(a, b) + .05)
                assertTrue("Dark=$dark, ${fg.toUInt().toString(16)}/${bg.toUInt().toString(16)}: ${ratio}", ratio >= 4.5)
            }
        }
    }

    private fun luminance(rgb: Int): Double {
        fun c(shift: Int): Double {
            val x = ((rgb ushr shift) and 255) / 255.0
            return if (x <= .04045) x / 12.92 else ((x + .055) / 1.055).pow(2.4)
        }
        return .2126 * c(16) + .7152 * c(8) + .0722 * c(0)
    }
}
