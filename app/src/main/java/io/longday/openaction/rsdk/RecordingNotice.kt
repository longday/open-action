package io.longday.openaction.rsdk

internal data class NoticeSettings(val enabled: Boolean = false, val intervalSeconds: Int = 10) {
    val intervalMs get() = intervalSeconds * 1_000L

    companion object {
        fun parse(enabled: Boolean, interval: String): NoticeSettings? =
            interval.toIntOrNull()?.takeIf { it > 0 }?.let { NoticeSettings(enabled, it) }
    }
}

/** When to send the notification again during a recording. A late report neither ends the recording nor repeats it early. */
internal class NoticeSchedule {
    private var last: Long? = null

    /** Returns false once the recording is over. */
    fun update(now: Long, report: Long?, settings: NoticeSettings, send: () -> Unit): Boolean {
        if (!settings.enabled || report == null) {
            last = null
            return false
        }
        val fresh = now - report in 0L..CameraLinks.NUMERIC_FRESH_MS
        if (fresh && last.let { it == null || now - it >= settings.intervalMs }) {
            last = now
            send()
        }
        return true
    }
}
