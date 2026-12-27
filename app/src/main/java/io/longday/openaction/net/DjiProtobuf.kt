package io.longday.openaction.net

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object DjiProtobuf {
    fun ByteBuffer.message(number: Int) = field(number, 2)

    // Visit only the named protobuf paths. Each nested reader is confined to its field.
    fun ByteBuffer.field(number: Int, wire: Int): ByteBuffer? {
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

    fun ByteBuffer.varint(): Long {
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

    private fun malformed(): Nothing = throw UnsupportedVideoMetadata("Invalid telemetry message")
}
