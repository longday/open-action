package io.longday.openaction.rsdk

/** One entry per camera. A key from a closed transport can never address its replacement. */
internal class CameraLinks<T> {
    companion object {
        const val NUMERIC_FRESH_MS = 4_000L
    }

    class Key(val address: String, val generation: Long)

    class Link<T>(val key: Key, val transport: T) {
        var connected = false
            private set
        var numeric: RsdkProtocol.CameraStatus? = null
            private set
        var numericAtMs: Long? = null
            private set
        private var format: CaptureFormat? = null
        var text: RsdkProtocol.ModeInfo? = null
            set(value) {
                field = value
                if (value != null) format = CaptureFormat.fromText(value, format)
            }

        fun freshNumeric(nowMs: Long): RsdkProtocol.CameraStatus? {
            val at = numericAtMs ?: return null
            return if (nowMs - at in 0L..NUMERIC_FRESH_MS) numeric else null
        }

        fun telemetry(nowMs: Long): GpsSyncState.RemoteStatus {
            val current = freshNumeric(nowMs)
            val details = if (current == null && numeric != null) text?.param?.takeIf { it.isNotBlank() }
                else format?.details
            return remoteTelemetry(current, text, details)
        }

        var stopPending = false
            private set

        fun markConnected() { connected = true }
        /** Returns whether the reported recording state changed. */
        fun observeNumeric(status: RsdkProtocol.CameraStatus, receivedAtMs: Long): Boolean {
            val changed = numeric?.recording != status.recording
            if (numeric?.mode != status.mode) text = null
            val reported = text
            if (reported == null || reported.name.equals(status.modeName, ignoreCase = true)) {
                format = CaptureFormat.fromNumeric(status, format)
            }
            numeric = status
            numericAtMs = receivedAtMs
            if (status.status in 0..2) stopPending = false
            return changed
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

    fun latestRecordingMs(): Long? {
        var latest: Long? = null
        for (link in current.values) {
            val at = link.numericAtMs ?: continue
            if (link.connected && link.numeric?.recording == true && (latest == null || at > latest)) latest = at
        }
        return latest
    }

    fun recording(nowMs: Long) = current.values.any { recording(it.key, nowMs) }

    fun recording(key: Key?, nowMs: Long) = ready(key)?.freshNumeric(nowMs)?.recording == true

    /** Live mode may have been entered by another app. */
    fun liveMode(key: Key?, nowMs: Long) = ready(key)?.freshNumeric(nowMs)?.mode.let { it == 0x1A || it == 0x23 }

    fun close(key: Key?): T? = get(key)?.let { current.remove(it.key.address)?.transport }
}
