package dev.konraditurbe.osmosis.camera

import org.junit.Assert.*
import org.junit.Test

class SliceInfoCharacterizationTest {
    @Test fun `store evidence and attribution match captures`() {
        check("nano_45.bin", -1, 0, false, false, 45, 45, false, true, 45, 45)
        check("nano_delete.bin", -1, 0, false, false, -1, 0, false, false, 45, 0)
        check("xtra_13.bin", -1, 0, false, false, 13, 13, true, true, 13, 13)
        check("xtra_delete.bin", -1, 0, false, false, -1, 0, false, false, 45, 0)
        check("oa6_sd_3.bin", -1, 0, false, false, -1, 0, false, false, 3, 0)
        check("oa6_internal_2.bin", -1, 0, false, false, -1, 0, false, false, 2, 0)
        check("op3_5_starred.bin", -1, 0, false, false, -1, 0, false, false, 5, 0)
        check("op3_9_pano.bin", -1, 0, false, false, -1, 0, false, false, 9, 0)
        check("op3_9_stars_moved.bin", -1, 0, false, false, -1, 0, false, false, 9, 0)
        check("op3_11_panos.bin", -1, 0, false, false, -1, 0, false, false, 11, 0)
        check("op3_15.bin", -1, 0, false, false, -1, 0, false, false, 15, 0)
        check("op3_29.bin", -1, 0, false, false, -1, 0, false, false, 29, 0)
        check("op4_45.bin", -1, 0, false, false, -1, 0, false, false, 45, 0)
        check("oa4_45.bin", -1, 0, false, false, -1, 0, false, false, 45, 0)
        check("nano_loop_internal_37.bin", -1, 0, false, false, -1, 0, false, false, 37, 0)
        check("nano_loop_expand.bin", -1, 0, false, false, -1, 0, false, false, 6, 0)
    }

    private fun check(name: String, sdDeclared: Int, sdRecords: Int, sdEnd: Boolean, sdEnded: Boolean,
                      intDeclared: Int, intRecords: Int, intEnd: Boolean, intEnded: Boolean, total: Int, known: Int) {
        val state = listingState()
        val files = state.collectStores(capture(name))
        val slices = state.lastSlices
        fun facts(store: Int) = with(slices.getValue(store)) { listOf(declared, records, endMarker, ended) }
        assertEquals("$name SD", listOf(sdDeclared, sdRecords, sdEnd, sdEnded), facts(0))
        assertEquals("$name internal", listOf(intDeclared, intRecords, intEnd, intEnded), facts(1))
        assertEquals(name, total, files.size)
        assertEquals(name, known, files.count { it.storageKnown })
    }
}
