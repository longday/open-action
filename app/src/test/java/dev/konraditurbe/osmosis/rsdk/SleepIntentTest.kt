package dev.konraditurbe.osmosis.rsdk

import org.junit.Assert.*
import org.junit.Test

class SleepIntentTest {
    @Test fun recentIntentOnlyAppliesToOriginalKeyAndExpires() {
        val a = CameraLinks.Key("A", 1)
        val sameGenerationAfterRestart = CameraLinks.Key("A", 1)
        val other = CameraLinks.Key("B", 1)
        val intent = SleepIntent(100)
        assertFalse(intent.pending(a, 0))
        intent.markQueued(a, 1000)
        assertTrue(intent.pending(a, 1099))
        assertFalse(intent.pending(a, 1100))
        assertFalse(intent.pending(sameGenerationAfterRestart, 1001))
        assertFalse(intent.pending(other, 1001))
        assertFalse(intent.pending(null, 1001))
        intent.clear(other)
        assertTrue(intent.pending(a, 1002))
        intent.clear(a)
        assertFalse(intent.pending(a, 1002))
    }

    @Test fun sleepIsDocumentedModeThree() {
        assertEquals(0x1A, RsdkProtocol.ID_POWER_MODE)
        assertArrayEquals(byteArrayOf(3), RsdkProtocol.sleepMode())
    }
}
