package dev.konraditurbe.osmosis.rsdk

/** A lost link near an intentional sleep should not be immediately woken by our retries. */
internal class SleepIntent(private val horizonMs: Long = 8_000L) {
    private var target: CameraLinks.Key? = null
    private var expires = 0L

    fun pending(key: CameraLinks.Key?, now: Long): Boolean =
        target != null && key === target && now < expires

    fun markQueued(key: CameraLinks.Key, now: Long) {
        target = key
        expires = now + horizonMs
    }

    fun clear(key: CameraLinks.Key?) {
        if (key === target) target = null
    }
}
