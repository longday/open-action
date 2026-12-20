package dev.konraditurbe.osmosis.rsdk

/** A lost link near an intentional sleep should not be immediately woken by our retries. */
internal class SleepIntent(private val horizonMs: Long = 8_000L) {
    private var target: CameraLinks.Key? = null
    private var expires = 0L

    fun expiresAt(key: CameraLinks.Key?): Long? = if (target != null && key === target) expires else null

    fun pending(key: CameraLinks.Key?, now: Long): Boolean = now < (expiresAt(key) ?: 0L)

    fun markQueued(key: CameraLinks.Key, now: Long) {
        target = key
        expires = now + horizonMs
    }

    fun clear(key: CameraLinks.Key?) {
        if (key === target) target = null
    }
}
