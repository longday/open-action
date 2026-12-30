package io.longday.openaction.rsdk

import kotlin.math.roundToInt

/** Same quantization for the R-SDK packet and the camera screen. Never log coordinates. */
internal class GpsPosition(latitude: Double, longitude: Double, accuracyMeters: Float?, private val fixMs: Long) {
    val lat1e7 = (latitude * 1e7).roundToInt()
    val lon1e7 = (longitude * 1e7).roundToInt()
    val accuracyMm = accuracyMeters?.let { (it * 1000).roundToInt() }

    fun current(nowMs: Long): Boolean = nowMs - fixMs in 0..MAX_AGE_MS

    companion object {
        const val MAX_AGE_MS = 30_000L
    }
}
