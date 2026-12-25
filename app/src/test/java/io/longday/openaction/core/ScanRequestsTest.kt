package io.longday.openaction.core

import io.longday.openaction.core.ScanRequests.Gate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanRequestsTest {
    private val scans = ScanRequests()
    private val first = "AA:00:00:00:00:01"
    private val second = "AA:00:00:00:00:02"

    @Test fun identicalCameraNamesCannotOverrideTheRequestedAddress() {
        val request = scans.begin(true, files = second.lowercase())
        val advertisements = listOf(first to "Osmo", second to "Osmo", second to "Osmo")
        val opened = advertisements.mapNotNull { (address, _) -> scans.consumeFiles(request, address) }
        assertEquals(listOf(second), opened)
        assertNull(scans.current)
    }

    @Test fun permissionThenBluetoothResumesTheSameTargetOnce() {
        val request = scans.begin(true, files = first)
        scans.await(Gate.PERMISSION)
        assertNull(scans.consumeFiles(request, first))
        assertSame(request, scans.resume(Gate.PERMISSION))
        scans.await(Gate.BLUETOOTH)
        assertNull(scans.resume(Gate.PERMISSION))
        assertSame(request, scans.resume(Gate.BLUETOOTH))
        assertNull(scans.resume(Gate.BLUETOOTH))
        assertEquals(first, scans.consumeFiles(request, first.lowercase()))
    }

    @Test fun cancelledSystemPromptsCannotRestartDiscovery() {
        for (gate in Gate.entries) {
            val request = scans.begin(true, files = first)
            scans.await(gate)
            scans.finish()
            assertNull(scans.resume(gate))
            assertNull(scans.consumeFiles(request, first))
        }
    }

    @Test fun timeoutInvalidatesLateHitsEvenDuringRetryOfSameCamera() {
        val expired = scans.begin(true, files = first)
        assertFalse(scans.accepts(expired, second))
        scans.finish()
        assertNull(scans.current)
        val retry = scans.begin(true, files = first)
        assertNull(scans.consumeFiles(expired, first))
        assertEquals(first, scans.consumeFiles(retry, first))
    }

    @Test fun replacingOrForgettingAfterRowPublicationPreventsDispatch() {
        val old = scans.begin(true, files = first)
        assertTrue(scans.accepts(old, first))
        val replacement = scans.begin(true, files = second)
        assertNull(scans.consumeFiles(old, first))
        assertTrue(scans.accepts(replacement, second))
        scans.finish()
        assertNull(scans.consumeFiles(replacement, second))
    }

    @Test fun streamRecoverySurvivesPermissionButCannotLeakIntoTheNextScan() {
        val recovery = scans.begin(true, afterStream = first.lowercase())
        scans.await(Gate.PERMISSION)
        assertEquals(first, scans.resume(Gate.PERMISSION)?.afterStream)
        assertTrue(scans.accepts(recovery, second))
        val other = scans.begin(true, files = second)
        assertFalse(scans.accepts(recovery, first))
        assertNull(other.afterStream)
        assertEquals(second, scans.consumeFiles(other, second))
        assertNull(scans.begin(true).afterStream)
    }

    @Test fun generalDiscoveryDoesNotInheritFilesAndRetainsLegacyPickAcrossPermission() {
        val files = scans.begin(true, files = first)
        val general = scans.begin(true, pick = "Osmo")
        scans.await(Gate.PERMISSION)
        assertEquals("Osmo", scans.resume(Gate.PERMISSION)?.pick)
        assertTrue(scans.accepts(general, second))
        assertNull(scans.consumeFiles(files, first))
        assertNull(scans.consumeFiles(general, first))
    }
}
