package io.longday.openaction.export

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import io.longday.openaction.core.FileLog
import java.io.IOException
import java.nio.ByteBuffer

/** Camera storage that Android mounted as a drive, read through folders the owner allowed. */
internal class UsbSource(private val resolver: ContentResolver, private val trees: List<Uri>) : ExportSource {
    private fun <T> mounted(block: () -> T): T = try {
        block()
    } catch (e: RuntimeException) {
        // The provider rejects a drive that was unplugged or whose access was withdrawn.
        throw SourceLost(e)
    }

    override fun list(checkpoint: () -> Unit): ExportSource.Listing = mounted {
        val clips = ArrayList<Clip>()
        var unreadable = 0
        fun walk(tree: Uri, folder: String, depth: Int) {
            checkpoint()
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
            val rows = resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder), columns, null, null, null)
                ?: throw SourceLost()
            rows.use {
                while (it.moveToNext()) {
                    val id = it.getString(0)
                    val name = it.getString(1)
                    if (it.getString(2) == Document.MIME_TYPE_DIR) {
                        if (depth > 0 && !name.startsWith('.')) walk(tree, id, depth - 1)
                    } else if (ExportSource.original(name)) {
                        val path = cameraPath(id)
                        if (path == null || it.getLong(3) <= 0) unreadable++
                        else clips += Clip(path, it.getLong(3), DocumentsContract.buildDocumentUriUsingTree(tree, id).toString())
                    }
                }
            }
        }
        for (tree in trees) walk(tree, mediaFolder(DocumentsContract.getTreeDocumentId(tree)), DEPTH)
        ExportSource.Listing(clips, unreadable)
    }

    private fun <T> open(clip: Clip, use: (ParcelFileDescriptor.AutoCloseInputStream) -> T): T = mounted {
        val file = resolver.openFileDescriptor(clip.location.toUri(), "r") ?: throw SourceLost()
        ParcelFileDescriptor.AutoCloseInputStream(file).use {
            if (it.channel.size() != clip.bytes) throw IOException("The file on the camera has changed")
            use(it)
        }
    }

    override fun read(clip: Clip, offset: Long, size: Int): ByteArray = open(clip) {
        val data = ByteBuffer.allocate(size)
        while (data.hasRemaining()) if (it.channel.read(data, offset + data.position()) < 0) throw IOException("Incomplete read")
        data.array()
    }

    override fun copy(clip: Clip, offset: Long, sink: (ByteArray, Int) -> Unit) = open(clip) {
        it.channel.position(offset)
        val buffer = ByteArray(1024 * 1024)
        while (true) {
            val count = it.read(buffer)
            if (count < 0) break
            sink(buffer, count)
        }
    }

    override fun delete(clip: Clip): Boolean = mounted {
        val original = clip.location.toUri()
        val deleted = DocumentsContract.deleteDocument(resolver, original)
        if (deleted) preview(DocumentsContract.getDocumentId(original))?.let {
            // The clip is gone already, so a leftover preview does not change the result.
            try {
                DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(original, it))
            } catch (e: IOException) {
                FileLog.warning("Cannot delete a preview: ${e.javaClass.simpleName}")
            } catch (e: RuntimeException) {
                FileLog.warning("Cannot delete a preview: ${e.javaClass.simpleName}")
            }
        }
        deleted
    }

    override fun close() = Unit

    companion object {
        private const val DEPTH = 4
        private const val ROOT = "DCIM"

        /** The owner may allow the whole drive, its DCIM folder or one folder inside it. */
        fun mediaFolder(tree: String): String {
            val path = tree.substringAfter(':')
            return when {
                ROOT in path.split('/') -> tree
                path.isEmpty() -> tree + ROOT
                else -> "$tree/$ROOT"
            }
        }

        /** Whether the allowed folder leads to recordings. */
        fun hasMedia(resolver: ContentResolver, tree: Uri): Boolean = try {
            val folder = mediaFolder(DocumentsContract.getTreeDocumentId(tree))
            resolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, folder), arrayOf(Document.COLUMN_MIME_TYPE), null, null, null)
                ?.use { it.moveToFirst() && it.getString(0) == Document.MIME_TYPE_DIR } == true
        } catch (_: RuntimeException) {
            false
        }

        /** The low-resolution copy that the camera keeps next to a video, and removes with it over Wi-Fi. */
        fun preview(document: String): String? =
            if (document.endsWith(".MP4", ignoreCase = true)) document.dropLast(3) + "LRF" else null

        /** The same path that the camera reports over Wi-Fi. */
        fun cameraPath(document: String): String? {
            val parts = document.substringAfter(':').split('/')
            val root = parts.indexOf(ROOT)
            return if (root < 0) null else parts.drop(root).joinToString("/")
        }
    }
}
