package io.longday.openaction.camera

/** Schedule by elapsed time, not by the wall clock being corrected. */
internal class CameraClock {
    private var nextMs = 0L

    fun due(elapsedMs: Long) = elapsedMs >= nextMs

    fun requested(elapsedMs: Long) {
        nextMs = elapsedMs + 60_000L
    }
}
