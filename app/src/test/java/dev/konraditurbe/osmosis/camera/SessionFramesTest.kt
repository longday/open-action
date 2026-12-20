package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.net.DumlTransport.Companion.hex
import org.junit.Assert.*
import org.junit.Test

class SessionFramesTest {
    @Test fun `registration and playback payloads match captures`() {
        val device = ByteArray(62)
        "APP".toByteArray().copyInto(device, 1)
        device[41] = 2
        device[50] = 2
        device[51] = 8
        assertArrayEquals(device, SessionFrames.appDeviceInfo())
        assertArrayEquals(hex("170046237c415050000000000002"), SessionFrames.APP_PRESENCE)
        assertArrayEquals(hex("01010001"), SessionFrames.PLAYBACK_ENTER)
        assertArrayEquals(hex("01010000"), SessionFrames.PLAYBACK_LEAVE)
        assertArrayEquals(hex("02020000df69000000000010000a00") + "camcap_fov".toByteArray() + ByteArray(4),
            SessionFrames.subscription("camcap_fov", 0x69DF))
    }

    @Test fun `time uses 64 bit seconds and signed minute offset`() {
        val zone = java.util.TimeZone.getTimeZone("GMT-03:30")
        assertArrayEquals(hex("010005040302010000002eff09") + "GMT-03:30".toByteArray(),
            SessionFrames.setTimePayload(0x0102030405L * 1000 + 999, zone))
    }
}
