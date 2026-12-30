package io.longday.openaction.camera

import org.junit.Assert.*
import org.junit.Test

class ListingStateTest {
    @Test fun `a partial counter echo cannot hide the rest of the manifest`() {
        val original = capture("oa6_sd_3.bin")
        val split = original.indices.first { ListWire.readPathField(original, it, 1, "DCIM/") != null }
        val boundary = ListWire.readPathField(original, split, 1, "DCIM/")!!.end
        fun chunks(bytes: ByteArray, counter: Byte) = bytes.asList().chunked(250).mapIndexed { i, part ->
            reply(0, 0x27, byteArrayOf(0x4a, 1, 0, 0, counter, 0, i.toByte(), 0, 0, 0) + part.toByteArray())
        }
        val raw = (chunks(original.copyOfRange(0, boundary), 1) +
            chunks(original.copyOfRange(boundary, original.size), 7)).fold(byteArrayOf()) { a, b -> a + b }
        val files = listingState().collectStores(raw)
        assertEquals(decodeBlob(original).map { it.path }, files.map { it.path })
        assertTrue(files.first().storageKnown)
        assertTrue(files.drop(1).all { it.recoveredPath && !it.storageKnown && !it.deletable && it.cmdHandle == 0L })
    }

    /** An Action 6 declares no count, so nothing else tells a cut page from the last one. */
    @Test fun `page cut without a declared count is not the last one`() {
        val whole = capture("oa6_sd_3.bin")
        val second = whole.indices.filter { ListWire.readPathField(whole, it, 1, "DCIM/") != null }[1]
        fun state(data: ByteArray, final: Boolean) = listingState().also { state ->
            val chunks = data.asList().chunked(250)
            val raw = chunks.mapIndexed { i, part ->
                val last = if (final && i == chunks.lastIndex) 0x10 else 0
                reply(0, 0x27, byteArrayOf(0x4a, 1, 0, last.toByte(), 1, 0, i.toByte(), 0, 0, 0) + part.toByteArray())
            }.fold(byteArrayOf()) { a, b -> a + b }
            more = state.seed(state.collectStores(raw))
        }
        val zero = byteArrayOf(0, 0, 0, 0) + whole.copyOfRange(4, whole.size)
        assertTrue(state(zero.copyOf(second), final = false).lastSlices[Pagination.SD_STORE]!!.cut)
        assertTrue(more)
        assertFalse(state(zero, final = true).lastSlices[Pagination.SD_STORE]!!.cut)
        assertFalse(more)
    }
    private var more = false

    @Test fun `store that never answered leaves a gap`() {
        val state = listingState()
        state.seed(state.collectStores(capture("nano_45.bin"))) // SD answered: nothing there
        assertFalse(state.gap)
        val internal = listFrames("nano_45.bin").filter { it[15].toInt() != 1 }.fold(byteArrayOf()) { a, b -> a + b }
        state.seed(state.collectStores(internal))
        assertTrue(state.gap)
    }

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
