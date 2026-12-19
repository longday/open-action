package dev.konraditurbe.osmosis.rsdk

import java.util.Locale

/** DJI 001A companion advertisement. This is a wake attempt, not camera confirmation. */
internal object CameraWake {
    const val MANUFACTURER_ID = 0x4B57
    const val BROADCAST_MS = 2000
    private val addressPattern = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")

    private fun key(address: String): String? =
        address.uppercase(Locale.ROOT).takeIf(addressPattern::matches)

    fun manufacturerPayload(address: String): ByteArray? {
        val octets = (key(address) ?: return null).split(':').map { it.toInt(16).toByte() }
        if (octets.all { it == 0.toByte() } || octets.all { it == 0xff.toByte() }) return null
        return byteArrayOf('P'.code.toByte(), *octets.asReversed().toByteArray())
    }

    /** Process-local by design. An elapsed timestamp cannot survive process or device restarts. */
    class RecentSleep {
        private val queued = LinkedHashMap<String, Long>()
        @Synchronized fun mark(address: String, model: Int?, at: Long) {
            if (model !in setOf(0xFF33, 0xFF44, 0xFF55) || manufacturerPayload(address) == null) return
            val addressKey = key(address) ?: return
            queued.entries.removeAll { at - it.value !in 0L..MAX_MS }
            queued.remove(addressKey)
            if (queued.size >= 16) queued.remove(queued.keys.first())
            queued[addressKey] = at
        }

        @Synchronized fun ready(address: String, now: Long): Boolean =
            queued[key(address)]?.let { now - it in SETTLE_MS..MAX_MS } == true

        @Synchronized fun clear(address: String) { queued.remove(key(address)) }

        companion object {
            private const val SETTLE_MS = 8_000L
            // Conservative 29-minute limit below DJI's documented <=30 minutes asleep.
            private const val MAX_MS = 29 * 60_000L
        }
    }

    val recentSleep = RecentSleep()
}
