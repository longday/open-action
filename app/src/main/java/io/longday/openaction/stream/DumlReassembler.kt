package io.longday.openaction.stream

import io.longday.openaction.duml.DjiCrc
import io.longday.openaction.duml.DjiMessage

/**
 * Reassembles DUML frames from raw notification bytes. [io.longday.openaction.ble.GattClient]
 * parses one notification at a time, so a frame split across two (or two frames sharing one) is
 * unreadable without this. Feed it everything; it returns the frames that are complete and holds
 * the remainder until the next notification completes them.
 */
internal class DumlReassembler {
    private var carry = ByteArray(0)

    fun feed(raw: ByteArray): List<DjiMessage> {
        val buf = if (carry.isEmpty()) raw else carry + raw
        val out = mutableListOf<DjiMessage>()
        var off = 0
        while (true) {
            // Resync past any leading byte that is not a start-of-frame.
            while (off < buf.size && (buf[off].toInt() and 0xFF) != 0x55) off++
            if (off + 4 > buf.size) break
            val high = buf[off + 2].toInt() and 0xFF
            val len = ((high and 3) shl 8) or (buf[off + 1].toInt() and 0xFF)
            if (high ushr 2 != 1 || len < 13) {
                off++
                continue
            }
            if (off + len > buf.size) {
                // Only a valid incomplete header may hold up subsequent frames.
                val crc = DjiCrc.computeCrc8(buf.copyOfRange(off, off + 3))
                if (crc == (buf[off + 3].toInt() and 0xFF)) break
                off++
                continue
            }
            val frame = try {
                DjiMessage.fromBytes(if (off == 0 && len == buf.size) buf else buf.copyOfRange(off, off + len))
            } catch (_: IllegalArgumentException) {
                off++
                continue
            }
            out += frame
            off += len
        }
        carry = if (off >= buf.size) ByteArray(0) else buf.copyOfRange(off, buf.size)
        return out
    }
}
