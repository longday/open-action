package io.longday.openaction.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamSettingsTest {
    private fun settings(profile: StreamProfile?) = streamSettings(
        profile, resolutionByte = 10, bitrateKbps = 4500, eisByte = 2,
        action5Pro = true, pin = "1234", identifier = "test",
    )

    @Test fun switchingToOpenNetworkDoesNotReuseCredentialsOrChangeVideoOptions() {
        val a = settings(StreamProfile("a", "Home", "rtmp://home/input/a", "home", " private "))
        val b = settings(StreamProfile("b", "Studio", "rtmp://studio/input/b", " open ", ""))
        assertFalse(b.stopOnly)
        assertEquals("rtmp://studio/input/b", b.url)
        assertEquals(" open ", b.ssid)
        assertEquals("", b.psk)
        assertEquals("rtmp://home/input/a", a.url)
        assertEquals("home", a.ssid)
        assertEquals(" private ", a.psk)
        assertEquals(a.resolutionByte, b.resolutionByte)
        assertEquals(a.bitrateKbps, b.bitrateKbps)
        assertEquals(a.eisByte, b.eisByte)
        assertEquals(a.fpsByte, b.fpsByte)
    }

    @Test fun standaloneStopDoesNotRequireOrCarryCredentials() {
        val stop = settings(null)
        assertTrue(stop.stopOnly)
        assertEquals("", stop.url)
        assertEquals("", stop.ssid)
        assertEquals("", stop.psk)
    }
}
