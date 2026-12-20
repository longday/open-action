package dev.konraditurbe.osmosis.net

/** Main-thread gate in front of process binding. Unregistering cannot recall an enqueued callback. */
internal class JoinAttempt<N : Any>(onTimeout: () -> Unit) {
    private var closed = false
    private var current: N? = null
    val deadline = Runnable { if (unavailable()) onTimeout() }

    fun available(network: N): Boolean {
        if (closed || current != null) return false
        current = network
        return true
    }

    fun unavailable(): Boolean {
        if (closed || current != null) return false
        close()
        return true
    }

    fun lost(network: N): Boolean {
        if (closed || current != network) return false
        close()
        return true
    }

    fun close() {
        closed = true
        current = null
    }
}
