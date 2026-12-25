package io.longday.openaction.ui.main

/** Sample cumulative file offsets, excluding bytes already present when a download resumes. */
internal class DownloadRate {
    private var startMs = 0L
    private var startBytes = 0L
    private var lastMs = 0L
    private var lastBytes = -1L

    fun reset() { lastBytes = -1L }

    fun sample(bytes: Long, nowMs: Long): Long? {
        val restart = lastBytes < 0 || bytes < lastBytes || nowMs - lastMs >= 2_000L
        lastMs = nowMs
        lastBytes = bytes
        val elapsed = nowMs - startMs
        if (!restart && elapsed < 1_000L) return null
        val rate = if (restart) null else (bytes - startBytes) * 1_000L / elapsed
        startMs = nowMs
        startBytes = bytes
        return rate
    }
}
