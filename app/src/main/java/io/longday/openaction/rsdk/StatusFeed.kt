package io.longday.openaction.rsdk

/** Android can keep a GATT handle open while rejecting every write as busy. */
internal class StatusFeed {
    private var lastStatus: Long? = null
    private var lastNumeric: Long? = null
    private var rejectedSince: Long? = null
    private var unanswered = 0
    val hasStatus get() = lastStatus != null

    /**
     * A camera switched off with its button keeps the Bluetooth link and accepts writes, but answers nothing.
     * Polls are counted instead of time because they pause while the phone sleeps. Sessions with only
     * text mode are left alone: it is not known whether they answer polls.
     */
    val silent get() = lastNumeric != null && unanswered >= SILENT_POLLS

    fun received(now: Long, numeric: Boolean) {
        lastStatus = now
        rejectedSince = null
        if (numeric) lastNumeric = now
        unanswered = 0
    }

    /** Only a numeric status tells whether the camera records, so text mode does not replace it. */
    fun needsPoll(now: Long) = quiet(lastNumeric ?: lastStatus, now)

    private fun quiet(since: Long?, now: Long) = since == null || now - since > QUIET_MS

    fun stalled(now: Long, accepted: Boolean): Boolean {
        if (accepted) {
            if (quiet(lastStatus, now)) unanswered++
            rejectedSince = null
            return false
        }
        val first = rejectedSince ?: now.also { rejectedSince = it }
        return now - first >= 10_000L
    }

    private companion object {
        const val SILENT_POLLS = 3
        const val QUIET_MS = 2_000L
    }
}
