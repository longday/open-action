package dev.konraditurbe.osmosis.camera

import org.junit.Assert.*
import org.junit.Test

class PlaybackModeTest {
    private val host = ScriptedHost()
    private val mode = PlaybackMode(host)
    private val enter = Send(2, 12, "01010001")

    @Test fun `already in playback needs no request and leave drains the reply`() {
        host.reportAfterSends = 0
        assertTrue(mode.enterConfirmed())
        assertTrue(mode.held)
        assertTrue(host.sends.isEmpty())
        mode.leave()
        assertEquals(listOf("recv:120", Send(2, 12, "01010000"), "recv:150"), host.events)
        assertFalse(mode.held)
    }

    @Test fun `second entry request is confirmed`() {
        host.reportAfterSends = 2
        assertTrue(mode.enterConfirmed())
        assertEquals(listOf(enter, enter), host.sends)
    }

    @Test fun `refusal switches to unacknowledged control prelude then enter`() {
        host.batches.add(emptyList())
        host.batches.add(listOf(reply(2, 12, byteArrayOf(1))))
        host.reportAfterSends = 9
        assertTrue(mode.enterConfirmed())
        assertTrue(host.lines.any { "playback refused" in it })
        assertEquals(listOf(enter) + List(6) { Send(1, 1, "0300000000040000000701", cmdType = 0) } +
            List(2) { Send(1, 1, "0000000000040000000401", cmdType = 0) }, host.sends)
    }

    @Test fun `silent control route stops after eight sends`() {
        assertFalse(mode.enterConfirmed(attempts = 0))
        assertEquals(8, host.sends.count { it.set == 1 && it.cmd == 1 })
        assertFalse(mode.held)
    }
}
