package io.longday.openaction.net

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile

internal class PreparedMedia private constructor(
    val name: String, val video: LocalVideo?, private val uri: Uri, private val mime: String
) {
    companion object {
        fun read(resolver: ContentResolver, uri: Uri, fromGallery: Boolean): PreparedMedia {
            val mime = resolver.getType(uri) ?: "application/octet-stream"
            if (!fromGallery || mime == "video/mp4") {
                val video = LocalVideo.read(resolver, uri)
                return PreparedMedia(video.name, video, uri, "video/mp4")
            }
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: throw IOException("Missing file name")
            val video = if (name.endsWith(".mp4", true)) LocalVideo.read(resolver, uri) else null
            return PreparedMedia(name, video, uri, if (video == null) mime else "video/mp4")
        }
    }

    /** Return names of outputs with no reliable GPS. Null means no usable cut. */
    fun deliver(resolver: ContentResolver, tree: Uri, cache: File, cut: VideoCut?, checkpoint: () -> Unit): List<String>? {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val created = ArrayList<Uri>(2)
        val missing = ArrayList<String>(2)
        val temporary = ArrayList<File>(2)
        fun scratch(): File = File.createTempFile("part-", ".mp4", cache).also { temporary.add(it) }
        try {
            val input = resolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open original")
            ParcelFileDescriptor.AutoCloseInputStream(input).use { source ->
                fun save(fileName: String, stream: FileInputStream, start: Long, end: Long) {
                    checkpoint()
                    val location = if (video == null) null else DjiLocationCopy.find(source.channel, start, end, checkpoint)
                    if (video != null && location == null) missing.add(fileName)
                    checkpoint()
                    // createDocument creates a sibling, never open an existing file by name for writing.
                    val target = DocumentsContract.createDocument(resolver, parent, mime, fileName)
                        ?: throw IOException("Cannot create destination")
                    created.add(target)
                    val output = resolver.openFileDescriptor(target, "w") ?: throw IOException("Cannot open destination")
                    ParcelFileDescriptor.AutoCloseOutputStream(output).use { out ->
                        if (location != null) {
                            stream.channel.position(0)
                            DjiLocationCopy.tag(stream.channel, out.channel, location, checkpoint)
                        } else {
                            if (video != null) stream.channel.position(0)
                            val buffer = ByteArray(256 * 1024)
                            while (true) {
                                checkpoint()
                                val n = stream.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                    checkpoint()
                }
                if (cut == null) {
                    save(name, source, 0, Long.MAX_VALUE)
                } else {
                    val first = scratch()
                    val second = if (cut is VideoCut.Split) scratch() else null
                    val result = RandomAccessFile(first, "rw").use { left ->
                        second?.let { RandomAccessFile(it, "rw") }.use { right ->
                            VideoSplit.write(source.fd, left.fd, right?.fd, cut, checkpoint)
                        }
                    }
                    val stem = name.substringBeforeLast('.')
                    when (result) {
                        LocalVideo.Result.NoKeyframe -> return null
                        is LocalVideo.Result.Trimmed -> first.inputStream().use { save("${stem}_trim.mp4", it, result.startUs, result.endUs) }
                        is LocalVideo.Result.Split -> {
                            first.inputStream().use { save("${stem}_p1.mp4", it, 0, result.boundaryUs) }
                            requireNotNull(second).inputStream().use { save("${stem}_p2.mp4", it, result.boundaryUs, Long.MAX_VALUE) }
                        }
                        else -> error("Unexpected cut result")
                    }
                }
            }
            created.clear()
            return missing
        } finally {
            for (file in temporary) file.delete()
            for (target in created) {
                try {
                    DocumentsContract.deleteDocument(resolver, target)
                } catch (_: IOException) {
                    // A removed document or disconnected provider cannot be cleaned up here.
                } catch (_: SecurityException) {
                    // Folder access was revoked during export.
                }
            }
        }
    }
}
