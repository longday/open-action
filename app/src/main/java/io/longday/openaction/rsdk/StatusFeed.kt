package io.longday.openaction.rsdk

/** Android can keep a GATT handle open while rejecting every write as busy. */
internal class StatusFeed {
    private var lastStatus: Long? = null
    private var rejectedSince: Long? = null
    val hasStatus get() = lastStatus != null

    fun received(now: Long) {
        lastStatus = now
        rejectedSince = null
    }

    fun needsPoll(now: Long) = lastStatus?.let { now - it > 2000L } ?: true

    fun stalled(now: Long, accepted: Boolean): Boolean {
        if (accepted) {
            rejectedSince = null
            return false
        }
        val first = rejectedSince ?: now.also { rejectedSince = it }
        return now - first >= 10_000L
    }
}
