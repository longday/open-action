package dev.konraditurbe.osmosis.net

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.provider.MediaStore
import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.core.urlPath
import dev.konraditurbe.osmosis.net.Action6FileOutcome.Status
import java.io.IOException

/** A read-only copy from the camera. Google Photos is responsible for all cloud operations. */
internal class Action6PhotoImporter(
    context: Context,
    private val http: HttpClient,
    private val ledger: SharedPreferences,
    private val log: (String) -> Unit,
) {
    private sealed interface CopyResult {
        data object Saved : CopyResult
        data object Cancelled : CopyResult
        data class Failed(val reason: Action6FailureReason, val error: String? = null) : CopyResult
    }

    private val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private val folder = "Pictures/Action6/"
    private val resolver = context.contentResolver

    fun run(camera: String, files: List<CameraFile>, active: () -> Boolean): Action6ImportResult {
        val outcomes = mutableListOf<Action6FileOutcome>()
        var interrupted = false
        for (file in files) {
            if (!active()) {
                interrupted = true
                break
            }
            if (file.ext != "JPG" && file.ext != "JPEG") continue
            val key = action6PhotoIdentity(camera, file.storage, file.path)
            val name = file.name.substringBeforeLast('.') + "_" + key.take(12) + ".jpg"
            val outcome = try {
                val duplicate = ledger.getBoolean(key, false) || alreadyPublished(name)
                if (!active()) {
                    null
                } else if (duplicate) {
                    ledger.edit().putBoolean(key, true).apply()
                    Action6FileOutcome(file.name, Status.DUPLICATE)
                } else when (val result = copy(file, name, active)) {
                    CopyResult.Saved -> {
                        // Keep independent history even if Google Photos later frees local space.
                        ledger.edit().putBoolean(key, true).commit()
                        Action6FileOutcome(file.name, Status.SAVED)
                    }
                    CopyResult.Cancelled -> null
                    is CopyResult.Failed -> Action6FileOutcome(file.name, Status.FAILED, result.reason, result.error)
                }
            } catch (e: Exception) {
                if (!active()) null
                else Action6FileOutcome(file.name, Status.FAILED, classifyAction6Error(e), e.javaClass.simpleName)
            }
            if (outcome == null || (outcome.status == Status.FAILED && !active())) {
                interrupted = true
                break
            }
            outcomes.add(outcome)
            if (outcome.status != Status.SAVED) log(action6OutcomeLogLine(outcome))
        }
        val result = Action6ImportResult(outcomes, interrupted || !active())
        log("Action 6 auto-import: ${result.saved} saved, ${result.duplicates} duplicates, " +
            "${result.failed} failed, interrupted=${result.interrupted}")
        return result
    }

    private fun alreadyPublished(name: String): Boolean = resolver.query(
        collection,
        arrayOf(MediaStore.MediaColumns._ID),
        "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0",
        arrayOf(name, folder),
        null,
    )?.use { it.moveToFirst() } == true

    private fun copy(file: CameraFile, name: String, active: () -> Boolean): CopyResult {
        val uri = resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: return CopyResult.Failed(Action6FailureReason.STORAGE)

        var published = false
        try {
            val stream = resolver.openOutputStream(uri, "w")
                ?: return CopyResult.Failed(Action6FailureReason.STORAGE)
            val sink = SinkCapture(stream)
            val checked = JpegOutput(sink)
            val result = try {
                sink.use {
                    if (!active()) return CopyResult.Cancelled
                    http.downloadDetailed(file.urlPath(), checked, 0) {
                        if (!active()) throw IOException("Camera session closed")
                    }
                }
            } catch (e: Exception) {
                // Closing the stream may throw a second error after a failed write.
                throw sink.error ?: e
            }
            if (!active()) return CopyResult.Cancelled
            val reason = classifyAction6Fetch(result.fetch, sink.error, checked.complete)
            if (reason != null) return CopyResult.Failed(reason, (sink.error ?: result.cause)?.javaClass?.simpleName)
            published = resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) == 1
            return if (published) CopyResult.Saved else CopyResult.Failed(Action6FailureReason.STORAGE)
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
    }

}
