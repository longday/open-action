package dev.konraditurbe.osmosis.rsdk

import org.junit.Assert.*
import org.junit.Test

class RemotePeersTest {
    @Test fun duplicateSelectsExistingPeerAndDoesNotCreateTransport() {
        val peers = RemotePeers<String>()
        val a = peers.add("A") { "transport-$it" }
        val b = peers.add("B") { "transport-$it" }
        assertEquals(1, a?.slot)
        assertEquals(2, b?.slot)
        assertEquals("B", peers.selectedAddress)
        assertSame(a, peers.add("A") { error("Duplicate address must not reconnect") })
        assertEquals("A", peers.selectedAddress)
        assertEquals(listOf(a, b), peers.values)
    }

    @Test fun disconnectSelectedKeepsOtherAndDoesNotReuseLiveSlot() {
        val peers = RemotePeers<String>()
        peers.add("A") { "A" }
        val b = peers.add("B") { "B" }
        assertNull(peers.add("C") { error("Capacity reached") })
        assertTrue(peers.select("A"))
        peers.remove("A")
        assertSame(b, peers.selected)
        assertEquals(1, peers.add("C") { "C" }?.slot)
        assertEquals(2, peers["B"]?.slot)
    }

    @Test fun retryBudgetBelongsToOnePeer() {
        val peers = RemotePeers<ReconnectSession>()
        val a = peers.add("A") { ReconnectSession() }!!.value
        val b = peers.add("B") { ReconnectSession() }!!.value
        val aToken = a.begin()
        val bToken = b.begin()
        assertTrue(a.connected(aToken, 0))
        assertTrue(b.connected(bToken, 0))
        assertNotNull(a.lost(aToken, 10))
        assertFalse(a.isCurrent(aToken))
        assertTrue(b.isCurrent(bToken))
        peers.remove("A")!!.value.stop()
        assertTrue(b.isCurrent(bToken))
    }
}
