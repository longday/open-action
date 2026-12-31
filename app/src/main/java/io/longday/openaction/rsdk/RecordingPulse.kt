package io.longday.openaction.rsdk

internal data class PulseSettings(val enabled: Boolean = true, val durationMs: Int = 100, val intervalSeconds: Int = 3) {
    val intervalMs get() = intervalSeconds * 1_000L

    companion object {
        fun parse(enabled: Boolean, duration: String, interval: String): PulseSettings? {
            val ms = duration.toIntOrNull() ?: return null
            val seconds = interval.toIntOrNull() ?: return null
            if (ms <= 0 || ms >= seconds * 1_000L) return null
            return PulseSettings(enabled, ms, seconds)
        }
    }
}

/** Deadlines are elapsed time. Do not replay missed pulses after the phone wakes. */
internal class RecordingPulse {
    private var lastStart: Long? = null
    private var validUntil = 0L
    private var pulseEnd = 0L

    fun update(now: Long, report: Long?, settings: PulseSettings, vibrate: (Int) -> Unit, cancel: () -> Unit): Long? {
        if (!settings.enabled || report == null || now - report !in 0L..CameraLinks.NUMERIC_FRESH_MS) {
            // A late report does not cut a pulse short.
            if (now < pulseEnd && (!settings.enabled || report == null)) {
                cancel()
                pulseEnd = 0L
            }
            lastStart = null
            return null
        }
        val last = lastStart
        val due = if (last == null || report >= validUntil) now else last + settings.intervalMs
        validUntil = report + CameraLinks.NUMERIC_FRESH_MS + 1
        if (now >= due && now >= pulseEnd) {
            vibrate(settings.durationMs)
            lastStart = now
            pulseEnd = now + settings.durationMs
            return minOf(now + settings.intervalMs, validUntil)
        }
        return minOf(maxOf(due, pulseEnd), validUntil)
    }
}
