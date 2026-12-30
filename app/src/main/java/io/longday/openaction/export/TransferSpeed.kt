package io.longday.openaction.export

/** The speed over the last seconds. It falls to zero when the camera stops sending. */
internal class TransferSpeed(private val now: () -> Long) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    /** Takes all bytes copied so far. Returns bytes per second, or null for the first sample. */
    fun sample(copied: Long): Long? {
        val at = now()
        samples.addLast(at to copied)
        while (samples.size > 2 && at - samples[1].first >= WINDOW_MS) samples.removeFirst()
        val (from, before) = samples.first()
        return if (at == from) null else (copied - before) * 1000 / (at - from)
    }

    private companion object {
        const val WINDOW_MS = 5_000L
    }
}
