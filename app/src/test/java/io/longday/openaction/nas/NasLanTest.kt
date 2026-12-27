package io.longday.openaction.nas

import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class NasLanTest {
    private fun ip(value: String) = InetAddress.getByName(value) as Inet4Address

    @Test fun missingLanCannotReuseCameraOrNonLocalAddress() {
        val lease = NasLanLease("camera")
        lease.update("camera", ip("192.168.2.12"))
        lease.update("lan", null)
        lease.update("lan", ip("169.254.1.9"))
        lease.update("lan", ip("203.0.113.2"))
        assertNull(lease.network)
        assertNull(lease.address)
    }

    @Test fun addressChangeAbortsDeliveryAndRetryUsesCurrentAddress() {
        val lease = NasLanLease("camera")
        val original = ip("192.168.1.5")
        val replacement = ip("192.168.1.7")
        assertTrue(lease.update("lan", original))
        assertTrue(lease.update("camera", null))
        assertTrue(lease.update("lan", original))
        assertFalse(lease.update("lan", replacement))
        assertEquals(original, lease.address)
        val retry = NasLanLease("camera")
        assertTrue(retry.update("lan", replacement))
        assertEquals(replacement, retry.address)
    }

    @Test fun neverMoveListenerAcrossNetworksEvenWithSameAddress() {
        val lease = NasLanLease("camera")
        val address = ip("10.0.0.5")
        lease.update("lan", address)
        assertFalse(lease.update("other", address))
        assertFalse(lease.update("lan", null))
        assertEquals("lan", lease.network)
    }
}
