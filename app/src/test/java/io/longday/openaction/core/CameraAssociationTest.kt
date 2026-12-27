package io.longday.openaction.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraAssociationTest {
    private val first = "AA:00:00:00:00:01"
    private val second = "AA:00:00:00:00:02"
    private val paired = mutableListOf<String>()
    private val selection = CameraAssociation { paired.add(it) }
    private val scans = ScanRequests()

    @Test fun manualOnlyWithoutPlatformSupport() {
        assertFalse(CameraAssociation.supported(25, true, true))
        assertFalse(CameraAssociation.supported(29, false, true))
        assertFalse(CameraAssociation.supported(36, true, false))
        assertTrue(CameraAssociation.supported(29, true, true))
        assertTrue(CameraAssociation.supported(33, true, true))
    }

    @Test fun denialOrMissingIdentityPreservesBothRowsAndAllowsManualDiscovery() {
        val rows = linkedMapOf(first to "One", second to "Two")
        for (result in listOf(null, "", "not an address")) {
            val request = scans.begin(true, association = selection)
            assertFalse(selection.approve(result))
            assertFalse(scans.accepts(request, first))
            request.refresh(rows)
            assertEquals(listOf("One", "Two"), rows.values.toList())
            scans.finish()
            val manual = scans.begin(true)
            assertTrue(scans.accepts(manual, first))
            assertTrue(scans.accepts(manual, second))
        }
        assertTrue(paired.isEmpty())
    }

    @Test fun approvalRequiresFreshMatchingAdvertisementAndPreservesOtherCamera() {
        val request = scans.begin(true, association = selection)
        val rows = mutableMapOf(first to "One", second to "Two")
        assertTrue(selection.approve(second.lowercase()))
        request.refresh(rows)
        assertEquals(mapOf(first to "One"), rows)
        assertFalse(scans.accepts(request, first))
        assertTrue(scans.accepts(request, second))
        selection.admit(first, permitted = true)
        assertTrue(paired.isEmpty())
        selection.admit(second, permitted = true)
        selection.admit(second, permitted = true)
        assertEquals(listOf(second), paired)
    }

    @Test fun revocationAfterApprovalDoesNotQueuePairingForLater() {
        selection.approve(first)
        selection.admit(first, permitted = false)
        selection.admit(first, permitted = true)
        assertTrue(paired.isEmpty())
    }

    @Test fun manualReplacementRetiresOutstandingPickerAndItsHits() {
        val owner = scans.begin(true, association = selection)
        scans.await(ScanRequests.Gate.ASSOCIATION)
        val manual = scans.begin(true)
        assertNull(scans.resume(ScanRequests.Gate.ASSOCIATION))
        selection.approve(first)
        assertFalse(scans.accepts(owner, first))
        assertTrue(scans.accepts(manual, second))
    }
}
