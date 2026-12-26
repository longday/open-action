package io.longday.openaction.net

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.abs

internal class DjiTimedGps(private val creationSeconds: Long) {
    private class Fix(val lat: Double, val lon: Double, val sampleMs: Long)

    private var candidate: Fix? = null
    private var clockSeconds: Long? = null
    private var clockStartMs = 0L
    private var frozen = false
    var schemaSeen = false
        private set

    // A sender timestamp is repeated across many frames. Keep the first frame, not the
    // last repetition, so a clock frozen for several seconds cannot pass on resumption.
    fun accept(sample: ByteBuffer, sampleMs: Long, inRange: Boolean = true): String? {
        sample.order(ByteOrder.LITTLE_ENDIAN)
        val schema = sample.message(1)?.message(1)?.message(1)
        if (schema != null) {
            if (schema != ACTION_6) throw IOException("Unsupported telemetry schema")
            schemaSeen = true
        }
        if (!schemaSeen) return null
        val gps = sample.message(3)?.message(4)?.message(2) ?: return null
        val position = gps.message(1) ?: return null
        val units = position.field(1, 0)?.varint() ?: 0L
        val lat = position.coordinate(2, units) ?: return null
        val lon = position.coordinate(3, units) ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return null
        val time = gps.message(6)?.message(1) ?: return null
        if (time.remaining() != 19) return null
        val seconds = try {
            LocalDateTime.parse(Charsets.US_ASCII.decode(time), UTC_TIME).toEpochSecond(ZoneOffset.UTC)
        } catch (_: DateTimeParseException) {
            return null
        }
        val ageMs = sampleMs - (seconds - creationSeconds) * 1000
        if (ageMs !in -2_000L..30_000L) return null
        // Pre-roll can establish a frozen clock, but never supply the part's position.
        if (seconds == clockSeconds) {
            if (sampleMs - clockStartMs >= 1000) frozen = true
        } else {
            val first = candidate
            if (first != null && !frozen && clockSeconds == seconds - 1 &&
                abs(1000 - (sampleMs - first.sampleMs)) <= 1000
            ) {
                return String.format(Locale.ROOT, "%+09.5f%+010.5f/", first.lat, first.lon)
            }
            clockSeconds = seconds
            clockStartMs = sampleMs
            frozen = false
            candidate = null
        }
        if (candidate == null && inRange) candidate = Fix(lat, lon, sampleMs)
        return null
    }

    private fun ByteBuffer.coordinate(number: Int, units: Long): Double? {
        val value = field(number, 1)?.double ?: return null
        return when (units) {
            0L -> Math.toDegrees(value)
            1L -> value
            else -> null
        }
    }

    private fun ByteBuffer.message(number: Int) = field(number, 2)

    // Visit only the named protobuf paths. Each nested reader is confined to its field.
    private fun ByteBuffer.field(number: Int, wire: Int): ByteBuffer? {
        rewind()
        var result: ByteBuffer? = null
        while (hasRemaining()) {
            val tag = varint()
            if (tag !in 8L..0xffffffffL) malformed()
            val type = tag.toInt() and 7
            val start = position()
            val size = when (type) {
                0 -> { varint(); position() - start }
                1 -> 8
                2 -> {
                    val length = varint()
                    if (length !in 0L..remaining().toLong()) malformed()
                    length.toInt()
                }
                5 -> 4
                else -> malformed()
            }
            if (type == 0) position(start)
            if (size > remaining()) malformed()
            if (tag.toInt() ushr 3 == number) {
                if (type != wire || result != null) malformed()
                result = slice().order(ByteOrder.LITTLE_ENDIAN)
                result.limit(size)
            }
            position(position() + size)
        }
        return result
    }

    private fun ByteBuffer.varint(): Long {
        var value = 0L
        for (shift in 0..63 step 7) {
            if (!hasRemaining()) malformed()
            val byte = get().toInt() and 255
            if (shift == 63 && byte > 1) malformed()
            value = value or ((byte and 127).toLong() shl shift)
            if (byte < 128) return value
        }
        malformed()
    }

    private fun malformed(): Nothing = throw IOException("Invalid telemetry message")

    private companion object {
        val ACTION_6: ByteBuffer = ByteBuffer.wrap("dvtm_ac206.proto".toByteArray())
        val UTC_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)
    }
}
