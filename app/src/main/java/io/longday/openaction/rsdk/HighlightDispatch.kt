package io.longday.openaction.rsdk

/** QS changes mode when idle. Only a fresh numeric recording observation can open this gate. */
internal object HighlightDispatch {
    private const val MAX_STATUS_AGE_MS = 1_500L
    private val modes = mapOf(
        ShootingMode.VIDEO.wireId to "VIDEO",
        ShootingMode.SLOW_MOTION.wireId to "SLOWMOTION",
        ShootingMode.HYPERLAPSE.wireId to "HYPERLAPSE",
    )

    fun <T> eligible(
        links: CameraLinks<T>, expected: CameraLinks.Key, selected: CameraLinks.Key?,
        model: Int?, nowMs: Long,
    ): Boolean {
        // Action 6 accepts short QS reports but did not save marks in either 4K48 HS check.
        if (expected !== selected || (model != 0xFF33 && model != 0xFF44)) return false
        val link = links.ready(expected) ?: return false
        if (link.stopPending) return false
        val status = link.numeric ?: return false
        val at = link.numericAtMs ?: return false
        val mode = modes[status.mode] ?: return false
        val textMode = link.text?.name?.filter(Char::isLetterOrDigit)
        return status.recording == true && nowMs - at in 0L..MAX_STATUS_AGE_MS &&
            (textMode == null || textMode.equals(mode, ignoreCase = true))
    }

    fun <T> sendOnce(
        links: CameraLinks<T>, expected: CameraLinks.Key, selected: CameraLinks.Key?,
        model: Int?, nowMs: Long, send: (T) -> Boolean,
        onError: (Throwable) -> Unit = {},
    ): Boolean {
        if (!eligible(links, expected, selected, model, nowMs)) return false
        val link = links.ready(expected) ?: return false
        return runCatching { send(link.transport) }.onFailure(onError).getOrDefault(false)
    }
}
