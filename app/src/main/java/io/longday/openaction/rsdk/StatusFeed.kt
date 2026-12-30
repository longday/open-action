package io.longday.openaction.rsdk

/** Android can keep a GATT handle open while rejecting every write as busy. */
internal class StatusFeed {
    private var lastStatus: Long? = null
    private var rejectedSince: Long? = null
    private var numericSeen = false
    private var unanswered = 0
    val hasStatus get() = lastStatus != null

    /**
     * A camera switched off with its button keeps the Bluetooth link and accepts writes, but answers nothing.
     * Polls are counted instead of time because they pause while the phone sleeps. Sessions with only
     * text mode are left alone: it is not known whether they answer polls.
     */
    val silent get() = numericSeen && unanswered >= SILENT_POLLS

    fun received(now: Long, numeric: Boolean) {
        lastStatus = now
        rejectedSince = null
        numericSeen = numericSeen || numeric
        unanswered = 0
    }

    fun needsPoll(now: Long) = lastStatus?.let { now - it > 2000L } ?: true

    fun stalled(now: Long, accepted: Boolean): Boolean {
        if (accepted) {
            unanswered++
            rejectedSince = null
            return false
        }
        val first = rejectedSince ?: now.also { rejectedSince = it }
        return now - first >= 10_000L
    }

    private companion object { const val SILENT_POLLS = 8 }
}
