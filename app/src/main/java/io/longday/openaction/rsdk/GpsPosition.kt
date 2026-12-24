package io.longday.openaction.rsdk

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Same quantization for the R-SDK packet and the recording panel. Never log coordinates. */
internal class GpsPosition(latitude: Double, longitude: Double, accuracyMeters: Float?, private val fixMs: Long) {
    val lat1e7 = (latitude * 1e7).roundToInt()
    val lon1e7 = (longitude * 1e7).roundToInt()
    val accuracyMm = accuracyMeters?.let { (it * 1000).roundToInt() }

    fun ageSeconds(nowMs: Long): Long? = (nowMs - fixMs).takeIf { it in 0..MAX_AGE_MS }?.div(1000)

    fun metresTo(other: GpsPosition): Int {
        val lat = Math.toRadians(lat1e7 / 1e7)
        val otherLat = Math.toRadians(other.lat1e7 / 1e7)
        val dy = sin((otherLat - lat) / 2)
        val dx = sin(Math.toRadians((other.lon1e7.toLong() - lon1e7) / 1e7) / 2)
        val a = dy * dy + cos(lat) * cos(otherLat) * dx * dx
        return (2 * 6_371_000 * asin(sqrt(a.coerceIn(0.0, 1.0)))).roundToInt()
    }

    companion object {
        const val MAX_AGE_MS = 30_000L
    }
}

/** Per camera link. Starting to observe an existing clip does not establish its origin. */
internal class RecordingPosition {
    private var seconds: Int? = null
    private var awaitingStart = false
    private var origin: GpsPosition? = null
    var latest: GpsPosition? = null
        private set

    fun reset() {
        seconds = null
        origin = null
        latest = null
        awaitingStart = false
    }

    fun observe(recording: Boolean?, elapsed: Int) {
        if (recording == null) return
        if (!recording) {
            reset()
            // Polling may first see the next clip several seconds after it starts.
            awaitingStart = true
            return
        }
        val previous = seconds
        if (previous == null) {
            awaitingStart = awaitingStart || elapsed <= 1
        } else if (elapsed < previous) {
            reset()
            awaitingStart = elapsed <= 1
        }
        seconds = elapsed
    }

    fun sent(position: GpsPosition?) {
        if (seconds == null) return
        latest = position
        if (awaitingStart && position != null) {
            origin = position
            awaitingStart = false
        }
    }

    fun distanceMetres(): Int? = latest?.let { origin?.metresTo(it) }
}
