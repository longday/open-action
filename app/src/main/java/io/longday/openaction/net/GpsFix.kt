package io.longday.openaction.net

import java.util.Locale

/** A verified position and when the camera was there. */
internal data class GpsFix(val lat: Double, val lon: Double, val atMs: Long) {
    /** ISO 6709, as videos store it. */
    val text: String get() = String.format(Locale.ROOT, "%+09.5f%+010.5f/", lat, lon)
}
