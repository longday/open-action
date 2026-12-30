package io.longday.openaction.net

import java.util.TreeMap
import kotlin.math.asin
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

    /**
     * The end of [track] is without GPS and only a later recording can fill it.
     * [cut] means every part of it needs a place, not only the whole video.
     */
    fun needsLater(track: DjiLocationCopy.Track, cut: Boolean): Boolean {
        val open = track.fixes.isEmpty() || cut && track.endMs - track.fixes.last().atMs > END_MS
        return open && fixes.lowerKey(track.endMs) != null && fixes.ceilingKey(track.endMs) == null
    }

    /** Null without a fix on both sides, or when they are more than [maxMeters] apart. */
    fun estimate(atMs: Long, maxMeters: Int): GpsFix? {
        val before = fixes.floorEntry(atMs)?.value ?: return null
        val after = fixes.ceilingEntry(atMs)?.value ?: return null
        if (meters(before, after) > maxMeters) return null
        val part = if (after.atMs == before.atMs) 0.0 else (atMs - before.atMs).toDouble() / (after.atMs - before.atMs)
        return GpsFix(
            before.lat + (after.lat - before.lat) * part,
            wrap(before.lon + wrap(after.lon - before.lon) * part), atMs,
        )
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
        /** A fix is confirmed by the next one, so the last seconds never have their own. */
        const val END_MS = 5_000L
    }
}
