package io.longday.openaction.export

import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.awaitCancellation

/** The camera is gone: unplugged, out of range or switched off. Repeating a request will not help. */
internal class SourceLost(cause: Throwable? = null) : IOException("Camera connection lost", cause)

/** Blocking access to the camera's originals over one connection. */
internal interface ExportSource : Closeable {
    /**
     * [unreadable] files are listed by the camera but did not report a usable size.
     * When not [complete], the camera has more files than it listed.
     */
    class Listing(val clips: List<Clip>, val unreadable: Int, val complete: Boolean = true)

    fun list(checkpoint: () -> Unit): Listing

    fun read(clip: Clip, offset: Long, size: Int): ByteArray

    /** Passes everything from [offset] to the end of the clip to [sink]. */
    fun copy(clip: Clip, offset: Long, sink: (ByteArray, Int) -> Unit)

    /** Returns when the camera starts to record. Never for a source that cannot record while it is connected. */
    suspend fun recording() {
        awaitCancellation()
    }

    /** Only for a clip whose copy was just verified. False when the camera did not confirm it. */
    fun delete(clip: Clip): Boolean

    companion object {
        /** Previews can be made again from the original. */
        private val PREVIEWS = setOf("LRF", "LRV", "XRF", "THM", "SCR")

        fun original(name: String) = !name.startsWith('.') && '.' in name &&
            name.substringAfterLast('.').uppercase() !in PREVIEWS
    }
}
