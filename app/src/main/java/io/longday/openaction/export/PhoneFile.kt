package io.longday.openaction.export

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.database.sqlite.SQLiteConstraintException
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import io.longday.openaction.net.SizedDelivery
import java.io.Closeable
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/** Results in Open Action in the phone's shared storage. */
internal class GalleryOutput(private val resolver: ContentResolver) : SizedDelivery.Output {
    override fun create(name: String) = PhoneFile.createResult(resolver, name)

    override fun publish(target: Uri, name: String): Uri {
        PhoneFile.publishResult(resolver, target, name)
        return target
    }
}

/** An original in the phone's shared storage. It stays there when the app is removed. */
internal class PhoneFile private constructor(
    private val resolver: ContentResolver,
    val uri: Uri,
    private val folder: String,
    private val name: String,
    private val checkpoint: () -> Unit,
    private val record: (String) -> Unit,
) : Landing, Closeable {
    private val file = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot open the original")
    private val output = FileOutputStream(file.fileDescriptor).channel
    private val input = FileInputStream(file.fileDescriptor).channel

    override var length = output.size()
        private set

    override fun append(buffer: ByteArray, count: Int) = storing {
        val data = ByteBuffer.wrap(buffer, 0, count)
        while (data.hasRemaining()) length += output.write(data, length)
    }

    override fun read(offset: Long, size: Int): ByteArray = storing {
        val data = ByteBuffer.allocate(size)
        while (data.hasRemaining()) if (input.read(data, offset + data.position()) < 0) throw IOException("Incomplete original")
        data.array()
    }

    override fun clear() = storing {
        output.truncate(0)
        length = 0
    }

    override fun publish(digest: String) {
        // The camera's copy may be deleted next: do not leave this one in memory only.
        storing { file.fileDescriptor.sync() }
        // Android scans the storage after a restart. A file renamed meanwhile gets a new address this app cannot open.
        var waits = 0
        while (scanning()) {
            // The hidden copy stays and is finished next time.
            if (waits++ == SCAN_WAITS) throw StorageFailure(IOException("Android scans the storage for too long"))
            checkpoint()
            Thread.sleep(SCAN_MS)
        }
        storing { publish(resolver, uri, folder, name) }
        if (size(resolver, uri) != length) throw IOException("Android lost the finished copy")
        record(digest)
    }

    private fun scanning() = resolver.query(MediaStore.getMediaScannerUri(), null, null, null, null)
        ?.use { it.moveToFirst() && !it.isNull(0) } == true

    private fun <T> storing(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw StorageFailure(e)
    } catch (e: IllegalStateException) {
        // MediaStore ran out of free names for the file.
        throw StorageFailure(e)
    }

    override fun close() = file.close()

    companion object {
        private class Kind(val collection: Uri, val folder: String, val mime: String)

        private fun kind(name: String) = when (name.substringAfterLast('.').uppercase()) {
            "MP4" -> Kind(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies", "video/mp4")
            "MOV" -> Kind(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies", "video/quicktime")
            "JPG", "JPEG" -> Kind(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures", "image/jpeg")
            "DNG" -> Kind(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures", "image/x-adobe-dng")
            else -> Kind(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download", "application/octet-stream")
        }

        private const val FOLDER = "/Open Action/"
        private const val SCAN_MS = 200L
        /** One minute. */
        private const val SCAN_WAITS = 300

        private fun create(resolver: ContentResolver, kind: Kind, name: String, folder: String): Uri =
            resolver.insert(kind.collection, ContentValues().apply {
                put(MediaColumns.DISPLAY_NAME, name)
                put(MediaColumns.MIME_TYPE, kind.mime)
                put(MediaColumns.RELATIVE_PATH, folder)
                put(MediaColumns.IS_PENDING, 1)
            }) ?: throw IOException("Cannot create a file")

        /** Creates a hidden result where unprocessed originals are published. */
        fun createResult(resolver: ContentResolver, name: String): Uri = kind(name).let { create(resolver, it, name, it.folder + FOLDER) }

        fun publishResult(resolver: ContentResolver, uri: Uri, name: String) = publish(resolver, uri, kind(name).folder + FOLDER, name)

        private fun publish(resolver: ContentResolver, uri: Uri, folder: String, name: String) {
            val done = ContentValues().apply {
                put(MediaColumns.IS_PENDING, 0)
                put(MediaColumns.RELATIVE_PATH, folder)
            }
            val published = try {
                resolver.update(uri, done, null, null)
            } catch (_: SQLiteConstraintException) {
                // MediaStore still lists another file under this name, even if that file is gone.
                done.put(MediaColumns.DISPLAY_NAME, "${name.substringBeforeLast('.')} (${id(uri)}).${name.substringAfterLast('.')}")
                resolver.update(uri, done, null, null)
            }
            if (published == 0) throw IOException("Cannot publish the file")
        }

        /**
         * Continues [partial] or creates a hidden file. An original that waits for processing goes to a
         * separate folder. [created] stores the address before the first byte arrives.
         */
        fun open(
            resolver: ContentResolver, clip: Clip, partial: Uri?, process: Boolean, checkpoint: () -> Unit,
            created: (Uri) -> Unit, record: (Uri, String) -> Unit,
        ): PhoneFile = try {
            val kind = kind(clip.name)
            val folder = kind.folder + FOLDER + if (process) "Inbox/" else ""
            val uri = partial?.takeIf { size(resolver, it) != null } ?: create(resolver, kind, clip.name, folder).also(created)
            PhoneFile(resolver, uri, folder, clip.name, checkpoint) { record(uri, it) }
        } catch (e: IOException) {
            throw StorageFailure(e)
        } catch (e: IllegalStateException) {
            // MediaStore ran out of free names for the file.
            throw StorageFailure(e)
        }

        /** Null when the file is gone. */
        fun size(resolver: ContentResolver, uri: Uri): Long? = try {
            resolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            // Another installation owns a row with this number.
            null
        }

        fun name(resolver: ContentResolver, uri: Uri): String? =
            resolver.query(uri, arrayOf(MediaColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }

        fun id(uri: Uri) = ContentUris.parseId(uri)
    }
}
