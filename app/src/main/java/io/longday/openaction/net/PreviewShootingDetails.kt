package io.longday.openaction.net

import io.longday.openaction.ble.CameraModel
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.ShootingDetails
import io.longday.openaction.core.urlPath
import io.longday.openaction.net.DjiProtobuf.field
import io.longday.openaction.net.DjiProtobuf.message
import io.longday.openaction.net.DjiProtobuf.varint
import java.io.IOException
import java.nio.ByteBuffer

/** One per connected source. Call on a preview worker with the gallery's existing JPEG heads
 * and HttpClient::getRange. A missing still never triggers a second thumbnail request. */
internal class PreviewShootingDetails(
    private val modelId: Int?,
    private val heads: JpegHeads,
    private val getRange: (String, Long, Long) -> ByteArray?,
) {
    private val videos = object : LinkedHashMap<CameraFile, ShootingDetails>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CameraFile, ShootingDetails>) = size > 96
    }

    fun detailsFor(file: CameraFile): ShootingDetails? {
        if (file.isIndexed != (modelId == CameraModel.ID_MAVIC_3)) return null
        if (!file.isVideo) return heads.detailsFor(file)
        if (file.sizeBytes <= 0 || (file.ext != "MP4" && file.ext != "MOV")) return null
        val id = modelId ?: return null
        if (Schema.entries.none { it.model == id }) return null
        synchronized(videos) { videos[file]?.let { return it } }
        val path = file.urlPath()
        val result = try {
            val sample = DjiPreviewSample(file.sizeBytes) { start, end -> getRange(path, start, end) }.first()
                ?: return null
            val name = sample.message(1)?.message(1)?.message(1) ?: return null
            val schema = Schema.entries.firstOrNull { it.model == id && it.protocol == name } ?: return null
            val camera = sample.message(3)?.message(2) ?: return null
            schema.decode(camera) ?: return null
        } catch (_: IOException) {
            return null
        }
        synchronized(videos) { videos[file] = result }
        return result
    }

    // ExifTool DJI.pm (7bc31d0e), Protobuf table and its ac203 aliases. Paths below
    // are 3-2-N-1. Omit the unconfirmed Action shutter, debug-only EV and untested Cine.
    private enum class Schema(val model: Int, name: String, val isoField: Int, val shutterField: Int? = null) {
        ACTION4(0x0014, "ac203", 3),
        ACTION5(0x0015, "ac204", 3),
        ACTION6(0x0018, "ac206", 3),
        POCKET3(0x0020, "PP-101", 9, 10),
        MAVIC3(CameraModel.ID_MAVIC_3, "wm265e", 2, 3),
        MAVIC3_PRO(CameraModel.ID_MAVIC_3, "wm261", 9, 10);

        val protocol: ByteBuffer = ByteBuffer.wrap("dvtm_$name.proto".toByteArray())

        fun decode(camera: ByteBuffer): ShootingDetails? {
            val rawIso = camera.message(isoField)?.field(1, 5)?.float
            val iso = rawIso?.toInt()?.takeIf { it > 0 && it.toDouble() == rawIso.toDouble() }
            val shutter = shutterField?.let { camera.rational(it) }
            val aperture = when (this) {
                ACTION6 -> camera.rational(15)
                MAVIC3_PRO -> camera.rational(11)
                else -> null
            }
            val focal = if (this == ACTION6) camera.rational(14) else null
            if (iso == null && shutter == null && aperture == null && focal == null) return null
            return ShootingDetails(iso, shutter, null, aperture, focal)
        }

        // ExifTool Protobuf.pm: DJI rational = exactly two packed varints, not an I64.
        private fun ByteBuffer.rational(number: Int): Double? {
            val pair = message(number)?.message(1) ?: return null
            val numerator = pair.varint()
            val denominator = pair.varint()
            if (pair.hasRemaining() || numerator <= 0 || denominator <= 0) return null
            return numerator.toDouble() / denominator
        }
    }
}
