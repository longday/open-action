package dev.konraditurbe.osmosis.net

import java.io.IOException
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.CancellationException

enum class DownloadFailureReason(val endsJobImmediately: Boolean) {
    CONNECTION_LOST(false), STORAGE_FULL(true), PERMISSION_DENIED(true), CAMERA_BUSY(false),
    UNSUPPORTED(true), CANCELLED(true), UNKNOWN(false),
}

data class DownloadFailure(val reason: DownloadFailureReason, val detail: String)

internal enum class FailureStage { FETCH, SINK_WRITE, GALLERY, TRIM, OTHER }

internal fun shouldDropResumeKey(reason: DownloadFailureReason, rowExists: Boolean?): Boolean =
    rowExists == false && reason != DownloadFailureReason.PERMISSION_DENIED &&
        reason != DownloadFailureReason.STORAGE_FULL

internal inline fun classifyTrimFailure(cause: Exception, probe: () -> Boolean): DownloadFailureReason {
    val reason = classifyDownloadFailure(FailureStage.TRIM, cause)
    if (cause !is IOException || reason != DownloadFailureReason.UNKNOWN) return reason
    return classifyDownloadFailure(FailureStage.TRIM, cause, cameraReachable = probe())
}

internal fun classifyDownloadFailure(
    stage: FailureStage,
    cause: Throwable?,
    httpStatus: Int? = null,
    cameraReachable: Boolean? = null,
): DownloadFailureReason {
    val chain = generateSequence(cause) { it.cause }
    fun hasMessage(vararg signals: String) = chain.any { error ->
        val message = error.message ?: return@any false
        signals.any { message.contains(it, ignoreCase = true) }
    }
    return when {
        // InterruptedIOException includes socket timeouts, not just cancellation.
        chain.any { it is InterruptedException || it is CancellationException || it is ClosedByInterruptException } ->
            DownloadFailureReason.CANCELLED
        chain.any { it is SecurityException } || hasMessage("EACCES", "EPERM", "Permission denied") ->
            DownloadFailureReason.PERMISSION_DENIED
        hasMessage("ENOSPC", "No space left", "EDQUOT", "Disk quota") -> DownloadFailureReason.STORAGE_FULL
        stage == FailureStage.FETCH -> when {
            httpStatus == 404 || (httpStatus != null && httpStatus >= 500) -> DownloadFailureReason.CAMERA_BUSY
            httpStatus != null && httpStatus !in 200..299 -> DownloadFailureReason.UNSUPPORTED
            chain.any { it is IOException } -> DownloadFailureReason.CONNECTION_LOST
            else -> DownloadFailureReason.UNKNOWN
        }
        stage == FailureStage.TRIM -> when {
            chain.any { it is IllegalArgumentException || it is IllegalStateException } -> DownloadFailureReason.UNSUPPORTED
            chain.none { it is IOException } || cameraReachable == null -> DownloadFailureReason.UNKNOWN
            cameraReachable -> DownloadFailureReason.UNSUPPORTED
            else -> DownloadFailureReason.CONNECTION_LOST
        }
        else -> DownloadFailureReason.UNKNOWN
    }
}
