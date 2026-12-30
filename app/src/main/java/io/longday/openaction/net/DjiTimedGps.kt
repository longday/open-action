package io.longday.openaction.net

import io.longday.openaction.net.DjiProtobuf.field
import io.longday.openaction.net.DjiProtobuf.message
import io.longday.openaction.net.DjiProtobuf.varint
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.abs

/** What the camera wrote into one frame. Without reception it repeats its last position and [seconds], the GPS clock. */
internal class GpsReading(val fix: GpsFix, val seconds: Long)

/** The camera's own clock can be hours off, so only the GPS clock tells a live position from a repeated one. */
internal class DjiTimedGps {
    private var candidate: GpsFix? = null
    private var clockSeconds: Long? = null
    private var clockStartMs = 0L
    private var frozen = false
    var schemaSeen = false
        private set

    fun read(sample: ByteBuffer, sampleMs: Long): GpsReading? {
        sample.order(ByteOrder.LITTLE_ENDIAN)
        val schema = sample.message(1)?.message(1)?.message(1)
        if (schema != null) {
            if (schema != ACTION_6) throw UnsupportedVideoMetadata("Unsupported telemetry schema")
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
        return GpsReading(GpsFix(lat, lon, sampleMs), seconds)
    }

    // A sender timestamp is repeated across many frames. Keep the first frame, not the
    // last repetition, so a clock frozen for several seconds cannot pass on resumption.
    fun accept(reading: GpsReading): GpsFix? {
        val seconds = reading.seconds
        val sampleMs = reading.fix.atMs
        if (seconds == clockSeconds) {
            if (sampleMs - clockStartMs >= 1000) frozen = true
        } else {
            val first = candidate
            if (first != null && !frozen && clockSeconds == seconds - 1 &&
                abs(1000 - (sampleMs - first.atMs)) <= 1000
            ) {
                return first
            }
            clockSeconds = seconds
            clockStartMs = sampleMs
            frozen = false
            candidate = null
        }
        if (candidate == null) candidate = reading.fix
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

    private companion object {
        val ACTION_6: ByteBuffer = ByteBuffer.wrap("dvtm_ac206.proto".toByteArray())
        val UTC_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)
    }
}
