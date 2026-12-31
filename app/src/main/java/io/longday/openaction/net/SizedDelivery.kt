package io.longday.openaction.net

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.system.Os
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlin.math.abs

/** Writes one received original as one file or as parts no larger than the limit. */
internal object SizedDelivery {
    class Result(val parts: Int, val withoutLocation: Int, val estimated: Int)

    interface Output {
        /** Creates a file that others do not take for a finished one. */
        fun create(name: String): Uri

        /** Gives the complete file its final name and returns its address. */
        fun publish(target: Uri, name: String): Uri
    }

    // Room for the location tag added after the part is measured.
    private const val TAG_BYTES = 64L * 1024
    private const val END_US = 200_000L

    fun splits(bytes: Long, maxBytes: Long) = bytes + TAG_BYTES > maxBytes

    /** Where the last part of a video starts. Zero for a video that stays whole. */
    fun lastPartUs(input: FileInputStream, maxBytes: Long?, checkpoint: () -> Unit): Long =
        if (maxBytes == null || !splits(input.channel.size(), maxBytes)) 0
        else VideoSplit.plan(input.fd, maxBytes - TAG_BYTES, checkpoint).last().startUs

    /**
     * Results are published only after all of them are complete and checked, so an uploader watching the
     * folder never sees a partial video. [maxBytes] is null to keep a video whole. [created] receives every document before it is
     * written: after a crash the caller deletes them and starts again.
     * [progress] receives the bytes written so far and all bytes to write: a cut video is written twice.
     * [estimate] gives a location for a video or part that starts at this microsecond and has no GPS.
     * [preview] is a low-resolution copy of the video with its name. It is cut at the same moments and gets the same
     * locations, and [Result] does not count it.
     */
    fun deliver(
        resolver: ContentResolver, original: Uri, name: String, video: Boolean, preview: Pair<Uri, String>?, destination: Output, cache: File,
        gps: Boolean, maxBytes: Long?, estimate: (Long) -> LocationTag?, created: (Uri) -> Unit,
        progress: (Long, Long) -> Unit, checkpoint: () -> Unit,
    ): Result {
        val outputs = ArrayList<Pair<Uri, String>>()
        var parts = 0
        var withoutLocation = 0
        var estimated = 0
        var complete = false
        try {
            val input = resolver.openFileDescriptor(original, "r") ?: throw IOException("Cannot open original")
            ParcelFileDescriptor.AutoCloseInputStream(input).use { source ->
                val durationUs = if (video) LocalVideo.read(resolver, original).durationMs * 1000 else 0
                val whole = !video || maxBytes == null || !splits(source.channel.size(), maxBytes)
                val previewBytes = preview?.let { (uri, _) -> resolver.openFileDescriptor(uri, "r")?.use { it.statSize } } ?: 0
                val total = (source.channel.size() + previewBytes) * if (whole) 1 else 2
                var before = 0L
                fun report(bytes: Long) = progress(minOf(before + bytes, total), total)
                /** The interval is on the original's clock. [previewUs] is the length of a part of the preview. */
                fun save(fileName: String, staged: FileChannel, startUs: Long, endUs: Long, previewUs: Long? = null) {
                    checkpoint()
                    val target = destination.create(fileName)
                    created(target)
                    outputs.add(target to fileName)
                    val output = resolver.openFileDescriptor(target, "w") ?: throw IOException("Cannot open destination")
                    ParcelFileDescriptor.AutoCloseOutputStream(output).use { out ->
                        val step = {
                            checkpoint()
                            report(Os.fstat(out.fd).st_size)
                        }
                        if (video && gps) {
                            var guess: LocationTag? = null
                            val tagged = DjiLocationCopy.prepare(source.channel, staged, out.channel, startUs, endUs,
                                { estimate(startUs).also { guess = it } }, step)
                            if (previewUs == null) if (!tagged) withoutLocation++ else if (guess != null) estimated++
                        } else {
                            var position = 0L
                            while (position < staged.size()) {
                                step()
                                val moved = staged.transferTo(position, 1024 * 1024, out.channel)
                                if (moved <= 0) throw IOException("Incomplete original")
                                position += moved
                            }
                        }
                        out.fd.sync()
                    }
                    before += staged.size()
                    val written = resolver.openFileDescriptor(target, "r")?.use { it.statSize } ?: -1
                    if (written < staged.size() || maxBytes != null && video && previewUs == null && written > maxBytes ||
                        !(video && gps) && written != staged.size()) {
                        throw IOException("Unexpected output size")
                    }
                    if (video) {
                        val expectedMs = (previewUs ?: (minOf(endUs, durationUs) - startUs)) / 1000
                        if (abs(LocalVideo.read(resolver, target).durationMs - expectedMs) > 1000) {
                            throw IOException("Unexpected output duration")
                        }
                    }
                }
                var cuts = emptyList<VideoCut.Trim>()
                if (whole) {
                    save(name, source.channel, 0, Long.MAX_VALUE)
                } else {
                    val stem = name.substringBeforeLast('.')
                    cuts = VideoSplit.plan(source.fd, maxBytes!! - TAG_BYTES, checkpoint)
                    cuts.forEachIndexed { index, cut ->
                        val scratch = File.createTempFile("part-", ".mp4", cache)
                        try {
                            RandomAccessFile(scratch, "rw").use {
                                val result = VideoSplit.write(source.fd, it.fd, null, cut) {
                                    checkpoint()
                                    report(it.length())
                                }
                                before += it.length()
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
                parts = outputs.size
                if (preview != null) {
                    val (address, previewName) = preview
                    val lengthUs = LocalVideo.read(resolver, address).durationMs * 1000
                    val small = resolver.openFileDescriptor(address, "r") ?: throw IOException("Cannot open the preview")
                    ParcelFileDescriptor.AutoCloseInputStream(small).use { file ->
                        if (whole) save(previewName, file.channel, 0, Long.MAX_VALUE, lengthUs)
                        // The camera can end the preview a little earlier than the original.
                        else for ((index, cut) in cuts.withIndex()) if (cut.startUs < lengthUs - END_US) {
                            val scratch = File.createTempFile("part-", ".mp4", cache)
                            try {
                                val result = RandomAccessFile(scratch, "rw").use {
                                    val near = VideoCut.Trim(cut.startUs, cut.endUs?.takeIf { end -> end < lengthUs - END_US })
                                    VideoSplit.write(file.fd, it.fd, null, near) {
                                        checkpoint()
                                        report(it.length())
                                    }
                                } as? LocalVideo.Result.Trimmed ?: throw IOException("Unexpected preview part")
                                before += scratch.length()
                                FileInputStream(scratch).use {
                                    save("${previewName.substringBeforeLast('.')}_p${index + 1}.mp4", it.channel, cut.startUs,
                                        cut.endUs ?: Long.MAX_VALUE, result.endUs - result.startUs)
                                }
                            } finally {
                                scratch.delete()
                            }
                        }
                    }
                }
            }
            checkpoint()
            for (index in outputs.indices) {
                val (partial, fileName) = outputs[index]
                val target = destination.publish(partial, fileName)
                created(target)
                outputs[index] = target to fileName
            }
            complete = true
            return Result(parts, withoutLocation, estimated)
        } finally {
            if (!complete) for ((target, _) in outputs) discard(resolver, target)
        }
    }

    fun discard(resolver: ContentResolver, target: Uri) {
        try {
            if (target.authority == MediaStore.AUTHORITY) resolver.delete(target, null, null)
            else DocumentsContract.deleteDocument(resolver, target)
        } catch (_: IOException) {
            // Already removed or its storage is gone.
        } catch (_: RuntimeException) {
            // Folder access was revoked, or the provider no longer knows the document.
        }
    }
}

/** The owner's folder. Unfinished files there end in ".partial". */
internal class FolderOutput(private val resolver: ContentResolver, tree: Uri) : SizedDelivery.Output {
    private val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    override fun create(name: String) =
        DocumentsContract.createDocument(resolver, parent, "application/octet-stream", "$name.partial")
            ?: throw IOException("Cannot create destination")

    override fun publish(target: Uri, name: String) = try {
        DocumentsContract.renameDocument(resolver, target, name) ?: target
    } catch (e: UnsupportedOperationException) {
        throw IOException("Folder does not support renaming", e)
    }
}
