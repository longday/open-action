package dev.konraditurbe.osmosis.net

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.provider.MediaStore
import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.core.urlPath
import java.io.IOException

/** A read-only copy from the camera. Google Photos is responsible for all cloud operations. */
internal class Action6PhotoImporter(
    private val context: Context,
    private val http: HttpClient,
    private val ledger: SharedPreferences,
) {
    data class Result(val saved: Int, val skipped: Int, val failed: Int)

    private val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private val folder = "Pictures/Action6/"
    private val resolver = context.contentResolver

    fun run(camera: String, files: List<CameraFile>, active: () -> Boolean): Result {
        var saved = 0
        var skipped = 0
        var failed = 0
        for (file in files) {
            if (!active()) break
            if (file.ext !in setOf("JPG", "JPEG")) continue
            val key = action6PhotoIdentity(camera, file.storage, file.path)
            val name = file.name.substringBeforeLast('.') + "_" + key.take(12) + ".jpg"
            try {
                if (ledger.getBoolean(key, false) || alreadyPublished(name)) {
                    ledger.edit().putBoolean(key, true).apply()
                    skipped++
                } else if (copy(file, name, active)) {
                    // Keep independent history even if Google Photos later frees local space.
                    ledger.edit().putBoolean(key, true).commit()
                    saved++
                } else {
                    failed++
                }
            } catch (_: Exception) {
                failed++
            }
        }
        return Result(saved, skipped, failed)
    }

    private fun alreadyPublished(name: String): Boolean = resolver.query(
        collection,
        arrayOf(MediaStore.MediaColumns._ID),
        "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0",
        arrayOf(name, folder),
        null,
    )?.use { it.moveToFirst() } == true

    private fun copy(file: CameraFile, name: String, active: () -> Boolean): Boolean {
        val uri = resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: return false

        var published = false
        try {
            val stream = resolver.openOutputStream(uri, "w") ?: return false
            val success = stream.use {
                val checked = JpegOutput(it)
                val fetch = http.download(file.urlPath(), checked, 0) {
                    if (!active()) throw IOException("Camera session closed")
                }
                fetch == HttpClient.Fetch.DONE && checked.complete
            }
            if (!success || !active()) return false
            published = resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) == 1
            return published
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
    }

}
