package dev.konraditurbe.osmosis.net

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentValues
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.IOException

internal data class LocalVideo(val uri: Uri, val name: String, val durationMs: Long) {
    companion object {
        fun read(resolver: ContentResolver, uri: Uri): LocalVideo {
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: throw IOException("Missing video name")
            val reader = MediaMetadataRetriever()
            try {
                input(resolver, uri).use { reader.setDataSource(it.fileDescriptor) }
                if (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes" ||
                    reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) != "video/mp4") {
                    throw IOException("Expected an MP4 video")
                }
                val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.takeIf { it > 0 } ?: throw IOException("Missing duration")
                return LocalVideo(uri, name, duration)
            } finally {
                reader.release()
            }
        }

        private fun input(resolver: ContentResolver, uri: Uri) =
            resolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot read video")
    }

    sealed interface Result {
        data object Located : Result
        data object NoLocation : Result
        data object NoKeyframe : Result
        data class Split(val boundaryUs: Long) : Result
        data class Trimmed(val startUs: Long, val endUs: Long) : Result
    }

    fun export(resolver: ContentResolver, cut: VideoCut?, checkpoint: () -> Unit): Result {
        val pending = ArrayList<Uri>(2)
        val stem = name.substringBeforeLast('.').substringAfterLast('/').take(80)
        fun output(suffix: String): ParcelFileDescriptor {
            checkpoint()
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "${stem}_$suffix.mp4")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/Open Action")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }) ?: throw IOException("Cannot create video")
            pending.add(uri)
            return resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot write video")
        }

        try {
            val result = ParcelFileDescriptor.AutoCloseInputStream(input(resolver, uri)).use { source ->
                if (cut == null) {
                    ParcelFileDescriptor.AutoCloseOutputStream(output("GPS")).use { target ->
                        if (!DjiLocationCopy.write(source.channel, target.channel, checkpoint)) return Result.NoLocation
                    }
                    Result.Located
                } else {
                    val split = cut is VideoCut.Split
                    output(if (split) "1" else "trim").use { first ->
                        (if (split) output("2") else null).use { second ->
                            VideoSplit.write(source.fd, first.fileDescriptor, second?.fileDescriptor, cut, checkpoint)
                        }
                    }
                }
            }
            checkpoint()
            // Publish the pair together; never expose the first part while writing the second.
            val publish = pending.mapTo(ArrayList(pending.size)) {
                ContentProviderOperation.newUpdate(it).withValue(MediaStore.MediaColumns.IS_PENDING, 0)
                    .withExpectedCount(1).build()
            }
            resolver.applyBatch(MediaStore.AUTHORITY, publish)
            pending.clear()
            return result
        } finally {
            for (item in pending) {
                try {
                    resolver.delete(item, null, null)
                } catch (_: RuntimeException) {
                    // MediaStore expires abandoned pending rows. Still try to remove the other part.
                }
            }
        }
    }
}
