package dev.konraditurbe.osmosis.rsdk

/** A lost link near an intentional sleep should not be immediately woken by our retries. */
internal class SleepIntent {
    companion object {
        const val SETTLE_MS = 8_000L
        private const val FRESH_MS = 4_000L

        fun canRequest(link: CameraLinks.Link<*>, now: Long): Boolean =
            link.connected && link.numeric?.let { it.status in 0..2 } == true &&
                link.numericAtMs?.let { now - it in 0L..FRESH_MS } == true
    }
    private var target: CameraLinks.Key? = null
    private var expires = 0L

    fun expiresAt(key: CameraLinks.Key?): Long? = if (target != null && key === target) expires else null

    private var lastStatusAt: Long? = null

    // Do not resume writes merely because a delayed main-thread callback is due.
    fun pending(key: CameraLinks.Key?): Boolean = expiresAt(key) != null

    fun observe(key: CameraLinks.Key, now: Long) {
        if (pending(key)) lastStatusAt = now
    }

    fun silent(key: CameraLinks.Key, now: Long): Boolean =
        pending(key) && now >= expires && lastStatusAt?.let { now - it in 0L..FRESH_MS } != true

    fun markQueued(key: CameraLinks.Key, now: Long) {
        target = key
        expires = now + SETTLE_MS
        lastStatusAt = null
    }

    fun clear(key: CameraLinks.Key?) {
        if (key === target) target = null
    }
}
