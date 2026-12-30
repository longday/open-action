package io.longday.openaction.camera

import io.longday.openaction.core.CameraFile
import org.junit.Assert.*
import org.junit.Test

class MediaListingTest {
    private val host = ScriptedHost()
    private val decoder = ManifestDecoder(host.log)
    private val state = ListingState(host.log, decoder, { 45 }, { false })
    private val listing = MediaListing(host, decoder, state)

    private fun enqueuePage(name: String) {
        val frames = listFrames(name)
        val (sd, internal) = frames.partition { it[15].toInt() == 1 }
        host.batches.add(sd)
        host.batches.add(emptyList())
        host.batches.add(emptyList())
        host.batches.add(internal)
        host.batches.add(sd) // answer to the retry
    }

    private fun query(payload: ByteArray) = Send(0, 0x26, payload.hexString())

    @Test fun `first Nano page releases both transfers then retries empty SD once`() {
        enqueuePage("nano_45.bin")
        val files = listing.fetchNewest(host.peerIp)
        val sd = query(ListWire.listCmd(1, 1L, 45))
        val release = query(ListWire.listRelease(1))
        assertEquals(listOf(sd, release, query(ListWire.listCmd(2, 0x40000001L, 45)),
            query(ListWire.listRelease(2)), sd, release), host.sends.filterNot { it.set == 0 && it.cmd == 0x88 })
        assertEquals(decodeBlob(capture("nano_45.bin")).map { it.copy(storage = 1, storageKnown = true) }, files)
        assertTrue(host.moreAvailable)
        assertEquals(0x40103600L, state.internalCursor)
        assertTrue(state.takePage(files, "repeat") { assertFalse(it) }.isEmpty())
    }

    @Test(expected = IncompleteListing::class)
    fun `silence on both stores is not a successful empty camera`() {
        listing.fetchNewest(host.peerIp)
    }

    @Test fun `explicitly empty stores still open an empty gallery`() {
        host.batches.add(listOf(1, 2).map {
            reply(0, 0x27, byteArrayOf(0x4a, 4, 0, 0, it.toByte(), 0, 0, 0, 0, 0))
        })
        assertTrue(listing.fetchNewest(host.peerIp).isEmpty())
    }

    @Test fun `short Xtra page ends browsing`() {
        enqueuePage("xtra_13.bin")
        assertEquals(13, listing.fetchNewest(host.peerIp).size)
        assertFalse(host.moreAvailable)
    }

    @Test fun `fresh page starts with playback then seeded SD cursor and resumes`() {
        val sd = decodeBlob(capture("oa6_sd_3.bin"))
        state.seed(sd)
        host.moreAvailable = true
        host.keepAliveOn = false
        host.batches.add(emptyList())
        host.batches.add(emptyList())
        // This fixture is already assembled, not a datagram capture. Wrap its chunks as SD data.
        val bytes = capture("oa6_sd_3.bin")
        host.batches.add(bytes.asList().chunked(200).mapIndexed { i, chunk ->
            reply(0, 0x27, byteArrayOf(0x4a, 1, 0, 0, 1, 0, i.toByte(), 0, 0, 0) + chunk.toByteArray())
        })
        listing.fetchNextPage()
        assertEquals(listOf("drop", "open:${host.peerIp}:false"), host.events.take(2))
        assertEquals(listOf(Send(2, 12, "01010001"), query(ListWire.listCmd(1, sd.minOf { it.handle }, 45))),
            host.sends.take(2))
        assertEquals(1, host.resumes)
    }

    @Test fun `registration failure and exception both resume the session`() {
        for (register in listOf<() -> Boolean>({ false }, { error("registration") })) {
            host.events.clear()
            host.register = register
            host.keepAliveOn = false
            host.moreAvailable = true
            assertTrue(listing.fetchNextPage().isEmpty())
            assertEquals(listOf("drop", "open:${host.peerIp}:false", "resume"), host.events)
        }
    }

    @Test fun `two unanswered pages stop retrying a populated store`() {
        host.moreAvailable = state.seed(state.collectStores(capture("nano_45.bin")))
        repeat(2) {
            host.keepAliveOn = false
            assertTrue(host.moreAvailable)
            listing.fetchNextPage()
        }
        assertFalse(host.moreAvailable)
        assertTrue(state.gap)
        assertTrue(host.lines.any { "went unanswered 2 pages running — giving up on it" in it })
    }

    @Test fun `expand requires a group and handle and orders its subframes`() {
        val lead = CameraFile("DCIM/DJI_001/DJI_20261103163418_0037_D_026.MP4", "", cmdHandle = 0x40100940L)
        for (invalid in listOf(lead.copy(path = "single.MP4"), lead.copy(cmdHandle = 0))) {
            assertEquals(listOf(invalid), listing.expandBurstGroup(invalid))
        }
        assertTrue(host.sends.isEmpty())
        host.manifest = capture("nano_loop_expand.bin")
        assertEquals((26..31).toList(), listing.expandBurstGroup(lead).map { it.subIndex })
        assertEquals(listOf(query(ListWire.groupCmd(1, lead.cmdHandle, 120)),
            Send(0, 0x26, "4a040e1001000000000001000000")), host.sends)
    }
}
