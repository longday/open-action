package io.longday.openaction.net

import java.util.TreeMap
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Estimates where the camera was without GPS, from the nearest fixes of this and other recordings. */
internal class GpsGaps {
    private val fixes = TreeMap<Long, GpsFix>()

    val last: GpsFix? get() = fixes.lastEntry()?.value

    fun add(fix: GpsFix) {
        fixes[fix.atMs] = fix
    }

    /** [track] has no fix since [lastPartMs], where its last part starts, and only a later recording can fill it. */
    fun needsLater(track: DjiLocationCopy.Track, lastPartMs: Long) =
        track.fixes.none { it.atMs >= lastPartMs } &&
            fixes.floorKey(lastPartMs) != null && fixes.ceilingKey(lastPartMs) == null

    /** Null without a fix on both sides, or when they are more than [maxMeters] apart. */
    fun estimate(atMs: Long, maxMeters: Int): LocationTag? {
        val before = fixes.floorEntry(atMs)?.value ?: return null
        val after = fixes.ceilingEntry(atMs)?.value ?: return null
        val meters = meters(before, after)
        if (meters > maxMeters) return null
        val part = if (after.atMs == before.atMs) 0.0 else (atMs - before.atMs).toDouble() / (after.atMs - before.atMs)
        val place = GpsFix(
            before.lat + (after.lat - before.lat) * part,
            wrap(before.lon + wrap(after.lon - before.lon) * part), atMs,
        )
        // Readable in any metadata viewer, so not translated.
        return LocationTag(place.text, "Estimated by Open Action between two GPS points ${ceil(meters).toInt()} m apart")
    }

    /** The shorter way across the 180th meridian. */
    private fun wrap(lon: Double) = if (lon > 180) lon - 360 else if (lon < -180) lon + 360 else lon

    private fun meters(a: GpsFix, b: GpsFix): Double {
        val lat = sin(Math.toRadians(b.lat - a.lat) / 2)
        val lon = sin(Math.toRadians(b.lon - a.lon) / 2)
        val h = lat * lat + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * lon * lon
        return 2 * EARTH_METERS * asin(sqrt(minOf(1.0, h)))
    }

    private companion object {
        const val EARTH_METERS = 6_371_000.0
    }
}
