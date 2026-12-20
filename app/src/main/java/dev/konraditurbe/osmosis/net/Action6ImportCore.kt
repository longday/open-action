package dev.konraditurbe.osmosis.net

import java.io.FilterOutputStream
import java.io.OutputStream
import java.security.MessageDigest

internal fun action6PhotoIdentity(camera: String, storage: Int, path: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest("${camera.uppercase()}\u0000$storage\u0000$path".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

/** Declaration order is the priority in the failure dialog. */
internal enum class Action6FailureReason { STORAGE_FULL, PERMISSION, STORAGE, NETWORK, UNSUPPORTED }

internal data class Action6FileOutcome(
    val name: String,
    val status: Status,
    val reason: Action6FailureReason? = null,
    val error: String? = null,
) {
    enum class Status { SAVED, DUPLICATE, FAILED }

    init {
        require((status == Status.FAILED) == (reason != null))
    }
}

internal class Action6ImportResult(val outcomes: List<Action6FileOutcome>, val interrupted: Boolean) {
    val saved = outcomes.count { it.status == Action6FileOutcome.Status.SAVED }
    val duplicates = outcomes.count { it.status == Action6FileOutcome.Status.DUPLICATE }
    val failed = outcomes.size - saved - duplicates
}

internal fun classifyAction6Error(error: Throwable): Action6FailureReason {
    var reason = Action6FailureReason.STORAGE
    for (cause in generateSequence(error) { it.cause }) {
        if (cause is SecurityException) return Action6FailureReason.PERMISSION
        val message = cause.message ?: continue
        if (message.contains("ENOSPC", ignoreCase = true) ||
            message.contains("No space left on device", ignoreCase = true)
        ) reason = Action6FailureReason.STORAGE_FULL
    }
    return reason
}

/** HttpClient reports sink failures as interrupted transfers and may then flush again. */
internal class SinkCapture(out: OutputStream) : FilterOutputStream(out) {
    var error: Exception? = null
        private set

    private inline fun capture(operation: () -> Unit) {
        try {
            operation()
        } catch (e: Exception) {
            if (error == null) error = e
            throw e
        }
    }

    override fun write(value: Int) = capture { out.write(value) }
    override fun write(data: ByteArray, offset: Int, count: Int) = capture { out.write(data, offset, count) }
    override fun flush() = capture { out.flush() }
    override fun close() = capture { super.close() }
}

internal fun classifyAction6Fetch(
    fetch: HttpClient.Fetch,
    sinkError: Throwable?,
    jpegComplete: Boolean,
): Action6FailureReason? = when {
    sinkError != null -> classifyAction6Error(sinkError)
    fetch != HttpClient.Fetch.DONE -> Action6FailureReason.NETWORK
    !jpegComplete -> Action6FailureReason.UNSUPPORTED
    else -> null
}

internal class Action6ImportSummary(
    val saved: Int,
    val duplicates: Int,
    val failed: Int,
    val groups: List<Group>,
) {
    class Group(val reason: Action6FailureReason, val count: Int, val examples: List<String>)
}

internal fun summarizeAction6Import(result: Action6ImportResult): Action6ImportSummary {
    if (result.failed == 0) return Action6ImportSummary(result.saved, result.duplicates, 0, emptyList())
    val groups = Action6FailureReason.entries.mapNotNull { reason ->
        var count = 0
        val examples = mutableListOf<String>()
        for (outcome in result.outcomes) {
            if (outcome.reason != reason) continue
            count++
            if (count <= 3) examples.add(outcome.name)
        }
        if (count == 0) null else Action6ImportSummary.Group(reason, count, examples)
    }
    return Action6ImportSummary(result.saved, result.duplicates, result.failed, groups)
}

internal fun action6OutcomeLogLine(outcome: Action6FileOutcome): String = when (outcome.status) {
    Action6FileOutcome.Status.SAVED -> "${outcome.name}: saved"
    Action6FileOutcome.Status.DUPLICATE -> "${outcome.name}: duplicate"
    Action6FileOutcome.Status.FAILED -> buildString {
        append("${outcome.name}: reason=${outcome.reason}")
        if (outcome.error != null) append(" error=${outcome.error}")
    }
}

/** Guard against publishing an empty/obviously truncated response or an HTTP error page as a photo. */
internal class JpegOutput(out: OutputStream) : FilterOutputStream(out) {
    private var size = 0L
    private var first = 0
    private var second = 0
    private var lastWasFF = false
    private var ended = false
    val complete: Boolean get() = first == 0xff && second == 0xd8 && ended

    override fun write(value: Int) {
        out.write(value)
        val byte = value and 255
        if (size == 0L) first = byte
        if (size == 1L) second = byte
        size++
        if (byte != 0) ended = size > 4 && lastWasFF && byte == 0xd9
        lastWasFF = byte == 0xff
    }

    override fun write(data: ByteArray, offset: Int, count: Int) {
        out.write(data, offset, count)
        if (count == 0) return
        if (size == 0L) first = data[offset].toInt() and 255
        if (size + count >= 2 && size < 2) second = data[offset + (1L - size).toInt()].toInt() and 255
        // Action 6 pads after EOI. Only inspect the suffix: an embedded thumbnail may end earlier.
        var end = offset + count - 1
        while (end >= offset && data[end] == 0.toByte()) end--
        if (end >= offset) {
            val precededByFF = if (end == offset) lastWasFF else data[end - 1] == 0xff.toByte()
            ended = size + (end - offset) >= 4 && precededByFF && data[end] == 0xd9.toByte()
        }
        lastWasFF = data[offset + count - 1] == 0xff.toByte()
        size += count
    }
}
