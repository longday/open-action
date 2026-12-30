package io.longday.openaction.net

import java.util.Locale

/** What a video says about its place. [note] is set when the place was not measured. */
internal class LocationTag(val text: String, val note: String? = null)

/** A verified position and when the camera was there. */
internal data class GpsFix(val lat: Double, val lon: Double, val atMs: Long) {
    /** ISO 6709, as videos store it. */
    val text: String get() = String.format(Locale.ROOT, "%+09.5f%+010.5f/", lat, lon)
}
