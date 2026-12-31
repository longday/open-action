package io.longday.openaction.stream

import io.longday.openaction.duml.DjiMessage

/** What the camera pushes by itself on the Bluetooth link of a stream. A missing push stays null. */
internal data class StreamReadings(
    val battery: Int? = null,
    val freeMb: Long? = null,
    /** Length of the recording on the camera, or null when it does not record. */
    val recordedS: Int? = null,
) {
    fun observe(frame: DjiMessage): StreamReadings {
        val p = frame.payload
        return when {
            frame.flags and 0x80 != 0 -> this
            frame.cmdSet == 0x0D && frame.cmdId == 0x02 && p.size >= 13 -> {
                val percent = p[if (p.size >= 21) 20 else 12].toInt() and 0xFF
                if (percent <= 100) copy(battery = percent) else this
            }
            // MEDIA_PROTOCOL.md §18. A store without capacity is not mounted.
            frame.cmdSet == 0x02 && frame.cmdId == 0x80 && p.size >= 31 -> copy(
                freeMb = if (u32(p, 5) in STORE_MB && u32(p, 9) <= u32(p, 5)) u32(p, 9) else freeMb,
                recordedS = if (p[0].toInt() and 0xC0 == 0x80) (p[29].toInt() and 0xFF) or ((p[30].toInt() and 0xFF) shl 8) else null,
            )
            else -> this
        }
    }

    private companion object {
        val STORE_MB = 1L..50_000_000L

        fun u32(p: ByteArray, at: Int) = (0..3).fold(0L) { value, i -> value or ((p[at + i].toLong() and 0xFF) shl (8 * i)) }
    }
}
