package dev.konraditurbe.osmosis.camera

import org.junit.Assert.*
import org.junit.Test

class DebugFlagsCharacterizationTest {
    @Test fun `page flags affect query count and continuation together`() {
        val size = CameraSession.debugPageSize
        val force = CameraSession.debugPageForce
        try {
            val state = listingState()
            fun count() = ListWire.listCmd(1, 1L, state.pageSize())[14].toInt()
            CameraSession.debugPageSize = 10
            assertEquals(10, count())
            assertTrue(Pagination.storeHasOlderPage(state.pageSize(), 10, true, null))
            for (invalid in listOf(0, 300)) {
                CameraSession.debugPageSize = invalid
                assertEquals(45, count())
            }
            CameraSession.debugPageForce = true
            val page = decodeBlob(capture("nano_45.bin")).take(1)
            assertTrue(state.seed(page))
            assertTrue(Pagination.stepPagination(state.pageSize(), CameraSession.debugPageForce,
                Long.MAX_VALUE, Long.MAX_VALUE, page, hashSetOf()).moreAvailable)
        } finally {
            CameraSession.debugPageSize = size
            CameraSession.debugPageForce = force
        }
    }
}
