package io.longday.openaction.nas

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest

/** Received originals in a phone folder the owner can see. They survive removing the app. */
internal object Inbox {
    class Item(val uri: Uri, val name: String, val video: Boolean)

    private class Folder(val collection: Uri, val path: String)

    private val videos = Folder(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Open Action/Inbox/")
    private val images = Folder(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures/Open Action/Inbox/")
    private val others = Folder(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/Open Action/Inbox/")

    private fun type(name: String): Pair<Folder, String> = when (name.substringAfterLast('.').uppercase()) {
        "MP4" -> videos to "video/mp4"
        "MOV" -> videos to "video/quicktime"
        "JPG", "JPEG" -> images to "image/jpeg"
        "DNG" -> images to "image/x-adobe-dng"
        else -> others to "application/octet-stream"
    }

    /** Returns the SHA-256 of what was stored. Nothing becomes visible unless it is complete. */
    fun publish(context: Context, source: Path, name: String, expected: Long, checkpoint: () -> Unit): String {
        val (folder, mime) = type(name)
        val resolver = context.contentResolver
        val uri = resolver.insert(folder.collection, ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, mime)
            put(MediaColumns.RELATIVE_PATH, folder.path)
            put(MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("Cannot create inbox file")
        var published = false
        try {
            val target = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot open inbox file")
            val digest = target.use {
                FileOutputStream(it.fileDescriptor).let { out ->
                    val sha = digest(source, checkpoint) { buffer, count -> out.write(buffer, 0, count) }
                    // The camera copy may be deleted next: do not leave this one in memory only.
                    it.fileDescriptor.sync()
                    if (it.statSize != expected) throw IOException("Stored length differs from original")
                    sha
                }
            }
            checkpoint()
            val done = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, done, null, null) == 0) throw IOException("Cannot publish inbox file")
            published = true
            return digest
        } finally {
            if (!published) resolver.delete(uri, null, null)
        }
    }

    fun digest(source: Path, checkpoint: () -> Unit, each: (ByteArray, Int) -> Unit = { _, _ -> }): String {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        Files.newInputStream(source, NOFOLLOW_LINKS).use { input ->
            while (true) {
                checkpoint()
                val count = input.read(buffer)
                if (count < 0) break
                sha.update(buffer, 0, count)
                each(buffer, count)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    /** Oldest first. Android returns only files this installation published. */
    fun items(context: Context): List<Item> = listOf(videos, images, others).flatMap { folder ->
        val columns = arrayOf(MediaColumns._ID, MediaColumns.DISPLAY_NAME)
        val found = ArrayList<Item>()
        context.contentResolver.query(
            folder.collection, columns, "${MediaColumns.RELATIVE_PATH} = ? AND ${MediaColumns.IS_PENDING} = 0",
            arrayOf(folder.path), MediaColumns._ID,
        )?.use {
            while (it.moveToNext()) {
                val name = it.getString(1) ?: continue
                found += Item(ContentUris.withAppendedId(folder.collection, it.getLong(0)), name,
                    name.endsWith(".mp4", ignoreCase = true))
            }
        }
        found
    }
}
