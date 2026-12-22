package dev.konraditurbe.osmosis.rsdk

import org.junit.Assert.*
import org.junit.Test

class SleepIntentTest {
    @Test fun sleepOnlyClosesTheOriginalSilentLinkAfterSettling() {
        val a = CameraLinks.Key("A", 1)
        val replacement = CameraLinks.Key("A", 1)
        val other = CameraLinks.Key("B", 1)
        val intent = SleepIntent()
        intent.markQueued(a, 1000)
        intent.observe(a, 1100)
        intent.observe(replacement, 8900)
        intent.observe(other, 8900)
        assertFalse(intent.silent(a, 8999))
        assertFalse(intent.silent(replacement, 9000))
        assertFalse(intent.silent(other, 9000))
        assertTrue(intent.silent(a, 9000))
        assertTrue(intent.pending(a))
        intent.clear(a)
        assertFalse(intent.pending(a))
        assertFalse(intent.silent(a, 9200))
    }

    @Test fun liveStatusRetainsLinkButDoesNotCarryOverToNextSleep() {
        val a = CameraLinks.Key("A", 1)
        val intent = SleepIntent()
        intent.markQueued(a, 1000)
        intent.observe(a, 5000)
        assertFalse(intent.silent(a, 9000))
        intent.clear(a)
        intent.markQueued(a, 9500)
        assertTrue(intent.silent(a, 17500))
    }

    @Test fun confirmationRequiresFreshIdleTelemetry() {
        val link = CameraLinks.Link(CameraLinks.Key("A", 1), Unit)
        link.markConnected()
        assertFalse(SleepIntent.canRequest(link, 1000))
        for (status in listOf(3, 5, 255, 1)) {
            link.observeNumeric(RsdkProtocol.CameraStatus(1, status, 0, 0, 0, null), 1000)
            assertEquals(status == 1, SleepIntent.canRequest(link, 5000))
            assertFalse(SleepIntent.canRequest(link, 5001))
        }
    }

    @Test fun sleepIsDocumentedModeThree() {
        assertEquals(0x1A, RsdkProtocol.ID_POWER_MODE)
        assertArrayEquals(byteArrayOf(3), RsdkProtocol.sleepMode())
    }
}
