package dev.konraditurbe.osmosis.net

import java.io.FilterOutputStream
import java.io.OutputStream
import java.security.MessageDigest

internal fun action6PhotoIdentity(camera: String, storage: Int, path: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest("${camera.uppercase()}\u0000$storage\u0000$path".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

/** Guard against publishing an empty/obviously truncated response or an HTTP error page as a photo. */
internal class JpegOutput(out: OutputStream) : FilterOutputStream(out) {
    private var size = 0L
    private var first = 0
    private var second = 0
    private var previous = 0
    private var last = 0
    val complete: Boolean get() =
        size > 4 && first == 0xff && second == 0xd8 && previous == 0xff && last == 0xd9

    override fun write(value: Int) {
        val data = byteArrayOf(value.toByte())
        write(data, 0, 1)
    }

    override fun write(data: ByteArray, offset: Int, count: Int) {
        out.write(data, offset, count)
        if (count == 0) return
        if (size == 0L) first = data[offset].toInt() and 255
        if (size + count >= 2 && size < 2) second = data[offset + (1L - size).toInt()].toInt() and 255
        previous = if (count == 1) last else data[offset + count - 2].toInt() and 255
        last = data[offset + count - 1].toInt() and 255
        size += count
    }
}
