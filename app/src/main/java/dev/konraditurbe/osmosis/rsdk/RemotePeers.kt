package dev.konraditurbe.osmosis.rsdk

/** Main-thread registry. Slot numbers are stable until that peer actually leaves. */
internal class RemotePeers<T>(private val capacity: Int = 2) {
    data class Peer<T>(val address: String, val slot: Int, val value: T)
    private val peers = linkedMapOf<String, Peer<T>>()
    var selectedAddress: String? = null
        private set
    val selected get() = peers[selectedAddress]
    val values get() = peers.values.toList()
    val isEmpty get() = peers.isEmpty()
    val full get() = peers.size >= capacity

    fun add(address: String, make: (Int) -> T): Peer<T>? {
        peers[address]?.let { select(address); return it }
        val slot = (1..capacity).firstOrNull { n -> peers.values.none { it.slot == n } } ?: return null
        return Peer(address, slot, make(slot)).also {
            peers[address] = it
            selectedAddress = address
        }
    }

    operator fun get(address: String) = peers[address]

    fun select(address: String): Boolean {
        if (address !in peers) return false
        selectedAddress = address
        return true
    }

    fun remove(address: String): Peer<T>? = peers.remove(address)?.also {
        if (selectedAddress == address) selectedAddress = peers.keys.firstOrNull()
    }
}
