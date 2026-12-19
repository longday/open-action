package dev.konraditurbe.osmosis.rsdk

/** One entry per camera. A key from a closed transport can never address its replacement. */
internal class CameraLinks<T> {
    class Key(val address: String, val generation: Long)

    class Link<T>(val key: Key, val transport: T) {
        var connected = false
            private set
        var numeric: RsdkProtocol.CameraStatus? = null
        var numericAtMs: Long? = null
        var text: RsdkProtocol.ModeInfo? = null

        var stopPending = false
            private set

        fun markConnected() { connected = true }
        fun observeNumeric(status: RsdkProtocol.CameraStatus, receivedAtMs: Long) {
            numeric = status
            numericAtMs = receivedAtMs
            if (status.status in 0..2) stopPending = false
        }

        fun dispatchRecording(start: Boolean, send: (T, Boolean) -> Boolean): Boolean {
            val accepted = send(transport, start)
            if (accepted && !start) stopPending = true
            return accepted
        }
    }

    private val current = mutableMapOf<String, Link<T>>()

    fun open(key: Key, transport: T) {
        check(key.address !in current) { "Close the previous camera link before opening another" }
        current[key.address] = Link(key, transport)
    }

    fun get(key: Key?): Link<T>? = key?.let { current[it.address]?.takeIf { link -> link.key == it } }

    fun ready(key: Key?): Link<T>? = get(key)?.takeIf { it.connected }

    fun close(key: Key?): T? = get(key)?.let { current.remove(it.key.address)?.transport }
}
