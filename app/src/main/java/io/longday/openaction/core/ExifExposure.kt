package io.longday.openaction.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ShootingDetails(
    val iso: Int?,
    val shutterSeconds: Double?,
    val exposureBiasEv: Double?,
    val fNumber: Double?,
    val focalLengthMm: Double?,
)

internal object ExifExposure {
    private val signature = "Exif\u0000\u0000".toByteArray()
    private const val SHORT = 3
    private const val LONG = 4
    private const val RATIONAL = 5
    private const val SRATIONAL = 10

    fun read(head: ByteArray, from: Int, end: Int): ShootingDetails? {
        val start = from + signature.size
        if (end - start < 8 || signature.indices.any { head[from + it] != signature[it] }) return null
        // TIFF offsets are relative to the byte-order marker, never to the enclosing JPEG.
        val tiff = ByteBuffer.wrap(head, start, end - start).slice()
        when (tiff.u16(0)) {
            0x4949 -> tiff.order(ByteOrder.LITTLE_ENDIAN)
            0x4d4d -> tiff.order(ByteOrder.BIG_ENDIAN)
            else -> return null
        }
        if (tiff.u16(2) != 42) return null
        var exif = 0
        tiff.entries(tiff.getInt(4)) { tag, type, value ->
            if (tag == 0x8769 && type == LONG) exif = tiff.getInt(value)
        }
        var iso: Int? = null
        var shutter: Double? = null
        var ev: Double? = null
        var aperture: Double? = null
        var focal: Double? = null
        tiff.entries(exif) { tag, type, value ->
            when (tag) {
                0x8827 -> if (type == SHORT) iso = tiff.u16(value).takeIf { it in 1..65534 }
                0x829a -> if (type == RATIONAL) shutter = tiff.rational(value)
                0x9204 -> if (type == SRATIONAL) ev = tiff.rational(value, signed = true)
                0x829d -> if (type == RATIONAL) aperture = tiff.rational(value)
                0x920a -> if (type == RATIONAL) focal = tiff.rational(value)
            }
        }
        if (iso == null && shutter == null && ev == null && aperture == null && focal == null) return null
        return ShootingDetails(iso, shutter, ev, aperture, focal)
    }

    private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xffff

    // Only follow IFD0 -> ExifIFD. Never chase thumbnail directories or arbitrary pointer chains.
    private inline fun ByteBuffer.entries(offset: Int, visit: (Int, Int, Int) -> Unit) {
        if (offset !in 8..limit() - 2) return
        val count = u16(offset)
        var entry = offset + 2
        if (count > (limit() - entry) / 12) return
        repeat(count) {
            if (getInt(entry + 4) == 1) visit(u16(entry), u16(entry + 2), entry + 8)
            entry += 12
        }
    }

    private fun ByteBuffer.rational(value: Int, signed: Boolean = false): Double? {
        val offset = getInt(value)
        if (offset !in 8..limit() - 8) return null
        val numerator = getInt(offset)
        val denominator = getInt(offset + 4)
        if (denominator == 0) return null
        if (signed) return numerator.toDouble() / denominator
        if (numerator == 0) return null
        return numerator.toUInt().toDouble() / denominator.toUInt().toDouble()
    }
}
