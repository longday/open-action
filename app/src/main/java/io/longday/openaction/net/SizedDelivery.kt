package io.longday.openaction.net

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlin.math.abs

/** Writes one received original to the owner's folder, in parts no larger than the limit. */
internal object SizedDelivery {
    class Result(val parts: Int, val withoutLocation: Int)

    // Room for the location tag added after the part is measured.
    private const val TAG_BYTES = 64L * 1024

    /**
     * Results get their final names only after all of them are complete and checked, so an uploader
     * watching the folder never sees a partial video. [created] receives every document before it is
     * written: after a crash the caller deletes them and starts again.
     */
    fun deliver(
        resolver: ContentResolver, original: Uri, name: String, video: Boolean, tree: Uri, cache: File,
        maxBytes: Long, created: (Uri) -> Unit, checkpoint: () -> Unit,
    ): Result {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val outputs = ArrayList<Pair<Uri, String>>()
        var withoutLocation = 0
        var complete = false
        try {
            val input = resolver.openFileDescriptor(original, "r") ?: throw IOException("Cannot open original")
            ParcelFileDescriptor.AutoCloseInputStream(input).use { source ->
                val durationUs = if (video) LocalVideo.read(resolver, original).durationMs * 1000 else 0
                fun save(fileName: String, staged: FileChannel, startUs: Long, endUs: Long) {
                    checkpoint()
                    val target = DocumentsContract.createDocument(
                        resolver, parent, "application/octet-stream", "$fileName.partial",
                    ) ?: throw IOException("Cannot create destination")
                    created(target)
                    outputs.add(target to fileName)
                    val output = resolver.openFileDescriptor(target, "w") ?: throw IOException("Cannot open destination")
                    ParcelFileDescriptor.AutoCloseOutputStream(output).use { out ->
                        if (video) {
                            if (!DjiLocationCopy.prepare(source.channel, staged, out.channel, startUs, endUs, checkpoint)) {
                                withoutLocation++
                            }
                        } else {
                            var position = 0L
                            while (position < staged.size()) {
                                checkpoint()
                                val moved = staged.transferTo(position, 1024 * 1024, out.channel)
                                if (moved <= 0) throw IOException("Incomplete original")
                                position += moved
                            }
                        }
                        out.fd.sync()
                    }
                    val written = resolver.openFileDescriptor(target, "r")?.use { it.statSize } ?: -1
                    if (written < staged.size() || video && written > maxBytes || !video && written != staged.size()) {
                        throw IOException("Unexpected output size")
                    }
                    if (video) {
                        val expectedMs = (minOf(endUs, durationUs) - startUs) / 1000
                        if (abs(LocalVideo.read(resolver, target).durationMs - expectedMs) > 1000) {
                            throw IOException("Unexpected output duration")
                        }
                    }
                }
                if (!video || source.channel.size() + TAG_BYTES <= maxBytes) {
                    save(name, source.channel, 0, Long.MAX_VALUE)
                } else {
                    val stem = name.substringBeforeLast('.')
                    VideoSplit.plan(source.fd, maxBytes - TAG_BYTES, checkpoint).forEachIndexed { index, cut ->
                        val scratch = File.createTempFile("part-", ".mp4", cache)
                        try {
                            RandomAccessFile(scratch, "rw").use {
                                val result = VideoSplit.write(source.fd, it.fd, null, cut, checkpoint)
                                // A different boundary would drop or repeat footage between parts.
                                if (result !is LocalVideo.Result.Trimmed || result.startUs != cut.startUs ||
                                    cut.endUs != null && result.endUs != cut.endUs
                                ) throw IOException("Unexpected part boundary")
                            }
                            FileInputStream(scratch).use {
                                save("${stem}_p${index + 1}.mp4", it.channel, cut.startUs, cut.endUs ?: Long.MAX_VALUE)
                            }
                        } finally {
                            scratch.delete()
                        }
                    }
                }
            }
            checkpoint()
            for (index in outputs.indices) {
                val (partial, fileName) = outputs[index]
                val target = DocumentsContract.renameDocument(resolver, partial, fileName) ?: partial
                created(target)
                outputs[index] = target to fileName
            }
            complete = true
            return Result(outputs.size, withoutLocation)
        } catch (e: UnsupportedOperationException) {
            throw IOException("Folder does not support renaming", e)
        } finally {
            if (!complete) for ((target, _) in outputs) discard(resolver, target)
        }
    }

    fun discard(resolver: ContentResolver, target: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, target)
        } catch (_: IOException) {
            // Already removed or its storage is gone.
        } catch (_: RuntimeException) {
            // Folder access was revoked, or the provider no longer knows the document.
        }
    }
}
