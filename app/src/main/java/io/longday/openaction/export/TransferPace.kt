package io.longday.openaction.export

/** Estimates the remaining time from the average speed of this run. */
internal class TransferPace(private val now: () -> Long) {
    private val started = now()
    private var paused = 0L
    private var skipped = 0L

    val spentMs get() = now() - started - paused

    /** Bytes that earlier runs had already copied say nothing about the speed. */
    fun skip(bytes: Long) {
        skipped += bytes
    }

    suspend fun pause(block: suspend () -> Unit) {
        val from = now()
        block()
        paused += now() - from
    }

    /** Zero until the speed is known. */
    fun leftMs(done: Long, total: Long): Long {
        val spent = spentMs
        val copied = done - skipped
        return if (spent < MIN_MS || copied < MIN_BYTES) 0 else (spent.toDouble() * (total - done) / copied).toLong()
    }

    private companion object {
        const val MIN_MS = 10_000L

        /** The first files are often small photos, and starting each file takes longer than copying it. */
        const val MIN_BYTES = 200_000_000L
    }
}
