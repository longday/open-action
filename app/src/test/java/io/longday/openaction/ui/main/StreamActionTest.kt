package io.longday.openaction.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamActionTest {
    @Test fun onlyOwnerCanCancelOrStopEvenWhenNoLongerAdvertising() {
        assertEquals(StreamAction.CANCEL, streamAction("aa", "AA", false, false, false, false))
        assertEquals(StreamAction.STOP, streamAction("aa", "AA", true, false, false, false))
        for (live in listOf(false, true)) {
            assertEquals(StreamAction.BUSY, streamAction("bb", "AA", live, false, true, false))
        }
    }

    @Test fun discoveryNeverStartsAStreamOrReplacesGps() {
        assertEquals(StreamAction.SEARCH, streamAction("aa", null, false, false, false, false))
        assertEquals(StreamAction.SCANNING, streamAction("aa", null, false, false, false, true))
        assertEquals(StreamAction.DISCONNECT_GPS, streamAction("aa", null, false, true, true, true))
        assertEquals(StreamAction.START, streamAction("aa", null, false, false, true, true))
    }

    @Test fun neverDisplayUserInfoOrStreamKeys() {
        assertEquals("example.org", streamHost("rtmp://user:pass@example.org:1935/app/key?token=value"))
        assertEquals("RTMP", streamHost("rtmp://example.org/invalid key"))
        assertEquals("RTMP", streamHost("stream-key"))
    }
}
