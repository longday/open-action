package io.longday.openaction.net

import io.longday.openaction.core.CameraFile

/** A synthetic DCF name and a filesystem path are both local to a device and storage. */
internal fun CameraFile.downloadSource(camera: String): String =
    "v2:${camera.length}:$camera:$storage:$fileIndex:$segSubIndex:$mtimeEpoch:$sizeBytes:$path"

internal enum class ResumeRow { MISSING, PENDING, PUBLISHED, CHANGED, UNVERIFIED }

/** Publication can succeed before the process records its acknowledgement. Never reopen it for writing. */
internal fun resumeRow(pending: Boolean?, completed: Long, readableBytes: Long?): ResumeRow = when {
    pending == null -> ResumeRow.MISSING
    pending -> ResumeRow.PENDING
    readableBytes == null || readableBytes < 0 -> ResumeRow.UNVERIFIED
    completed > 0 && readableBytes == completed -> ResumeRow.PUBLISHED
    else -> ResumeRow.CHANGED
}
