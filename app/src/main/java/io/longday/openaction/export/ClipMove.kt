package io.longday.openaction.export

import java.io.IOException

/** The phone could not store the file. Asking the camera again will not help. */
internal class StorageFailure(cause: Throwable? = null) : IOException("Cannot store the original", cause)

/** An original being written on the phone. It is hidden from other apps until [publish]. */
internal interface Landing {
    val length: Long
    fun append(buffer: ByteArray, count: Int)
    fun read(offset: Long, size: Int): ByteArray
    fun clear()

    /** Makes the finished file durable and visible, and records [digest] in the same step. */
    fun publish(digest: String)
}

/** Moves one clip to the phone. A partial file survives any failure and is continued next time. */
internal class ClipMove(
    private val source: ExportSource,
    private val checkpoint: () -> Unit,
    private val pause: suspend (Long) -> Unit,
    /** Returns once this many more bytes fit under the storage limit. */
    private val awaitRoom: suspend (Long) -> Unit,
    private val fits: (Long) -> Boolean,
) {
    private object LimitReached : IOException()

    /**
     * Returns whether the camera confirmed the deletion of its copy, if [delete] asked for it.
     * [preview] tells whether the clip's low-resolution copy may go too.
     */
    suspend fun run(clip: Clip, landing: Landing, delete: Boolean, preview: Boolean = true, progress: (Long) -> Unit): Boolean {
        val partial = landing.length
        // Another clip can have the same path and size. Its beginning must not get this clip's end.
        if (partial > clip.bytes || partial > 0 && !matches(clip, landing, partial)) landing.clear()
        progress(landing.length)
        var failures = 0
        while (landing.length < clip.bytes) {
            checkpoint()
            awaitRoom(clip.bytes - landing.length)
            val start = landing.length
            var checked = start
            try {
                source.copy(clip, start) { buffer, count ->
                    checkpoint()
                    val length = landing.length
                    if (length + count > clip.bytes) throw IOException("Camera sent too much")
                    if (length - checked >= CHECK_BYTES) {
                        checked = length
                        if (!fits(clip.bytes - length)) throw LimitReached
                    }
                    landing.append(buffer, count)
                    progress(length + count)
                }
            } catch (_: LimitReached) {
                continue
            } catch (e: IOException) {
                if (e is SourceLost || e is StorageFailure) throw e
                failures = if (landing.length > start) 1 else failures + 1
                if (failures >= ATTEMPTS) throw SourceLost(e)
                pause(RETRY_MS * failures)
            }
        }
        val digest = retrying { Samples.digest(clip.bytes) { offset, size -> source.read(clip, offset, size) } }
        if (digest != Samples.digest(clip.bytes, landing::read)) {
            landing.clear()
            throw IOException("The copy differs from the camera's file")
        }
        checkpoint()
        landing.publish(digest)
        return delete && try {
            source.delete(clip, preview)
        } catch (_: IOException) {
            false
        }
    }

    private suspend fun matches(clip: Clip, landing: Landing, length: Long) =
        retrying { Samples.digest(length) { offset, size -> source.read(clip, offset, size) } } == Samples.digest(length, landing::read)

    /** The camera answers with an error while it is busy. */
    private suspend fun <T> retrying(block: () -> T): T {
        var failures = 0
        while (true) {
            checkpoint()
            try {
                return block()
            } catch (e: IOException) {
                if (e is SourceLost || ++failures >= ATTEMPTS) throw e
                pause(RETRY_MS * failures)
            }
        }
    }

    private companion object {
        const val ATTEMPTS = 5
        const val RETRY_MS = 750L
        const val CHECK_BYTES = 64L * 1024 * 1024
    }
}
