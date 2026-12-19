package dev.konraditurbe.osmosis.core

import org.junit.Assert.*
import org.junit.Test

class FirstRunGuideTest {
    @Test fun cleanIdleDashboardOnly() {
        assertTrue(FirstRunGuide.showOffer(0, false, true, false, false))
        assertFalse(FirstRunGuide.showOffer(0, false, false, false, false))
        assertFalse(FirstRunGuide.showOffer(0, true, true, false, false))
    }

    @Test fun shortcutsAndRunningSessionsWinOverHelp() {
        assertFalse(FirstRunGuide.showOffer(0, false, true, true, false))
        assertFalse(FirstRunGuide.showOffer(0, false, true, false, true))
    }

    @Test fun openedOrSkippedGuideDoesNotKeepAppearing() {
        for (seen in listOf(FirstRunGuide.VERSION, FirstRunGuide.VERSION + 1)) {
            assertFalse(FirstRunGuide.showOffer(seen, false, true, false, false))
        }
    }
}
