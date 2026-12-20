package dev.konraditurbe.osmosis.camera

import org.junit.Assert.*
import org.junit.Test

class ListingStateTest {
    @Test fun `first page seeds each cursor and deduplicates subsequent pages`() {
        val state = listingState()
        val files = state.collectStores(capture("nano_45.bin"))
        assertTrue(state.seed(files))
        assertEquals(Pagination.NEWEST_SD, state.sdCursor)
        assertEquals(0x40103600L, state.internalCursor)
        assertTrue(state.takePage(files, "repeat") { assertFalse(it) }.isEmpty())
        val older = listOf(files.first().copy(path = "older", handle = 0x401035c0L))
        assertEquals(older, state.takePage(older, "older") { assertFalse(it) })
        assertTrue(state.takePage(older, "repeat") { assertFalse(it) }.isEmpty())
    }

    @Test fun `short answered slice latches the store`() {
        val state = listingState()
        val page = state.collectStores(capture("nano_45.bin"))
        state.seed(page)
        assertTrue(state.holds(Pagination.INTERNAL_STORE))
        state.collectStores(capture("xtra_13.bin")).also {
            state.noteEndedStores(it, sdMoved = false, internalMoved = true)
        }
        assertFalse(state.holds(Pagination.INTERNAL_STORE))
    }

    @Test fun `only silent populated stores need retry`() {
        val state = listingState()
        val page = decodeBlob(capture("nano_45.bin"))
        state.seed(page + page.map { it.copy(storage = 0, storageKnown = true, handle = 0x40060L) })
        state.collectStores(byteArrayOf())
        assertEquals(listOf(0, 1), state.unansweredStores(emptyList()))
        state.collectStores(capture("nano_45.bin")) // SD EMPTY, internal DONE
        assertTrue(state.unansweredStores(emptyList()).isEmpty())
    }
}
