package dev.konraditurbe.osmosis.core

private val controlCharacters = Regex("[\\p{Cc}\\p{Zl}\\p{Zp}]+")
private const val MESSAGE_LIMIT = 160

internal fun describeFailure(operation: String, cause: Throwable): String {
    val prefix = "$operation failed: ${cause.javaClass.simpleName}"
    val message = cause.message?.replace(controlCharacters, " ")?.trim()
    if (message.isNullOrEmpty()) return prefix
    val detail = if (message.length > MESSAGE_LIMIT) message.take(MESSAGE_LIMIT - 1) + "…" else message
    return "$prefix: $detail"
}

internal class BoundedFailureLog(private val intervalMs: Long) {
    private var lastLogMs: Long? = null

    @Synchronized fun shouldLog(nowMs: Long): Boolean {
        val last = lastLogMs
        if (last != null && nowMs - last < intervalMs) return false
        lastLogMs = nowMs
        return true
    }

    @Synchronized fun succeeded() { lastLogMs = null }
}
