package io.longday.openaction.net

import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.EmbeddedJpeg
import io.longday.openaction.core.ShootingDetails
import io.longday.openaction.core.thumbUrlPath

/** One per gallery loader, not per IP: different cameras reuse both addresses and DCF indices. */
internal class JpegHeads(private val getRange: (String, Long, Long) -> ByteArray?) {
    private val details = object : LinkedHashMap<String, ShootingDetails>(128, 0.75f, true) {
        // Bitmap hits do not re-read EXIF. Keep lightweight values beyond the 96-thumbnail window.
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ShootingDetails>) = size > 4096
    }

    fun detailsFor(file: CameraFile): ShootingDetails? = synchronized(details) {
        details[file.thumbUrlPath()]
    }

    fun thumbnail(thumbUrlPath: String): ByteArray? {
        val path = thumbUrlPath.removePrefix(CameraFile.EXIF_THUMB)
        val head = getRange(path, 0, EmbeddedJpeg.HEAD_BYTES - 1L) ?: return null
        var exposure: ShootingDetails? = null
        val thumbnail = EmbeddedJpeg.fromHeader(head) { exposure = it }
        synchronized(details) {
            val result = exposure
            if (result == null) details.remove(thumbUrlPath) else details[thumbUrlPath] = result
        }
        return thumbnail
    }
}
