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
        for (api in 29..36) assertTrue(CameraAssociation.supported(api, true, true))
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

    @Test fun passiveSightingsRequireOptInButExplicitSelectionStillPairsOnce() {
        val presence = LaunchReconnect.Presence()
        val saved = listOf(first, second)
        val seen = setOf(first, second)
        assertTrue(presence.eligible(saved, emptySet(), seen).isEmpty())
        presence.hold(first)
        assertEquals(listOf(second), presence.eligible(saved, seen, seen))
        assertEquals(listOf(second), presence.eligible(listOf(second), seen, seen))
        selection.approve(first)
        repeat(2) { selection.admit(first, permitted = true) }
        assertEquals(listOf(first), paired)
    }

    @Test fun disconnectBetweenSightingAndServiceStartSuppressesOnlyThatAddress() {
        val enabled = setOf(first, second)
        val presence = LaunchReconnect.presence
        val queued = presence.eligible(listOf(first, second), enabled, enabled)
        assertEquals(listOf(first, second), queued)
        try {
            LaunchReconnect.disconnected(first)
            assertEquals(listOf(second), presence.eligible(queued, enabled))
            assertTrue(presence.eligible(listOf(first), enabled, setOf(first)).isEmpty())
        } finally {
            presence.clear(first)
        }
    }

    @Test fun forgetCancelsOnlyMatchingSearchAndRejectsLateApproval() {
        val request = scans.begin(true, association = selection)
        scans.await(ScanRequests.Gate.ASSOCIATION)
        assertFalse(scans.forget(first))
        assertFalse(selection.approve(first))
        assertTrue(selection.approve(second))
        assertTrue(scans.accepts(request, second))
        assertTrue(scans.forget(second.lowercase()))
        assertFalse(scans.accepts(request, second))
        selection.admit(second, true)
        assertTrue(paired.isEmpty())
        assertNull(scans.resume(ScanRequests.Gate.ASSOCIATION))
    }

    @Test fun closeRetiresPickerHitsAndQueuedRestarts() {
        val request = scans.begin(true, association = selection)
        scans.await(ScanRequests.Gate.ASSOCIATION)
        scans.close()
        assertNull(scans.resume(ScanRequests.Gate.ASSOCIATION))
        selection.approve(first)
        assertFalse(scans.accepts(request, first))
        val late = scans.begin(true, association = selection)
        assertFalse(scans.accepts(late, first))
        assertNull(scans.current)
    }

    @Test fun removalUsesEveryMatchingIdButNeverANullOrUnrelatedAddress() {
        val records = listOf(1 to first, 2 to second, 3 to first.lowercase(), 4 to null)
        val removed = mutableListOf<Int>()
        assertTrue(CameraAssociation.removeMatching(first, { records }, { it.second }) { removed.add(it.first) })
        assertEquals(listOf(1, 3), removed)
        val legacy = mutableListOf(first, second)
        assertTrue(CameraAssociation.removeMatching(first.lowercase(), { legacy.toList() }, { it }) { legacy.remove(it) })
        assertEquals(listOf(second), legacy)
        assertTrue(CameraAssociation.removeMatching(first, { legacy }, { it }) { error("unrelated camera") })
    }

    @Test fun removalFailureDoesNotFallBackToRemovingAnotherDevice() {
        val records = listOf(first, second)
        val attempted = mutableListOf<String>()
        assertFalse(CameraAssociation.removeMatching<String>(first, { throw SecurityException() }, { it }) {
            attempted.add(it)
        })
        assertTrue(attempted.isEmpty())
        assertFalse(CameraAssociation.removeMatching(first, { records }, { it }) {
            attempted.add(it)
            throw IllegalArgumentException()
        })
        assertEquals(listOf(first), attempted)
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
