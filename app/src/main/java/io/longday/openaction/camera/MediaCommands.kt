package io.longday.openaction.camera

import io.longday.openaction.net.DumlTransport.Companion.le32
import io.longday.openaction.net.DumlTransport.Companion.u32le
import java.io.ByteArrayOutputStream

internal object MediaCommands {
    /** 0x02/0xff request: `40 2f 00 01 0b 00 00 00 [handle:u32-LE] 00 00`. */
    fun highlightCmd(handle: Long): ByteArray =
        byteArrayOf(0x40, 0x2f, 0x00, 0x01, 0x0b, 0x00, 0x00, 0x00) + le32(handle.toInt()) + byteArrayOf(0, 0)

    /** Decode the 0x02/0xff reply: `00 · 40 2f 00 01 · [len:u32] · [handle:u32] · [count:u8] · 00 ·
     *  { 00 [startMs:u32-LE] } × count`. Count at payload byte 13, first mark at 16, stride 5. */
    fun parseHighlights(p: ByteArray): List<Int> {
        if (p.size < 14 || p[0].toInt() != 0) return emptyList()
        val count = p[13].toInt() and 0xFF
        val marks = ArrayList<Int>(count)
        for (k in 0 until count) {
            val o = 16 + k * 5
            if (o + 4 > p.size) break
            marks.add(u32le(p, o).toInt())
        }
        return marks.sorted()
    }

    /**
     * Delete request payload: `[count:u8][handle:u32-LE …][counter:u32] 00 [count:u32] 01 01 00 00`.
     *
     * The field after the handles is a **per-request counter**, not a second copy of the count — it
     * advances 1, 2, 3… across a session exactly as the favourite counter does. With a single handle
     * the two are indistinguishable in one sample, which is how it came to be written as the count;
     * two consecutive deletes in a Mimo capture show `01` then `02` while the count stays `01`. So the
     * first delete of a session happened to be right and every one after it repeated a counter — the
     * shape a replay check rejects.
     *
     * Verified against Mimo↔Nano, `n=1` only. Multi-handle deletes are still inferred: the UI deletes
     * one file at a time, so that path has never been exercised on hardware.
     */
    internal fun deletePayload(handles: List<Long>, counter: Int): ByteArray = ByteArrayOutputStream().apply {
        write(handles.size and 0xFF)
        for (h in handles) write(le32(h.toInt()))
        write(le32(counter)); write(0x00); write(le32(handles.size)); write(byteArrayOf(0x01, 0x01, 0x00, 0x00))
    }.toByteArray()

    /**
     * Favourite request payload: `01 01 [handle:u32-LE][counter:u32-LE] 00 [on:u8] 00 00 00`.
     *
     * Byte-identical to Mimo's, verified against a Nano capture — including the counter, which
     * increments per request within a session rather than being a constant.
     */
    internal fun favoritePayload(handle: Long, counter: Int, on: Boolean): ByteArray =
        ByteArrayOutputStream().apply {
            write(byteArrayOf(0x01, 0x01)); write(le32(handle.toInt())); write(le32(counter))
            write(0x00); write(if (on) 0x01 else 0x00); write(byteArrayOf(0x00, 0x00, 0x00))
        }.toByteArray()

    fun replyStatus(reply: ByteArray): Int =
        if (reply.size >= 2) (reply[0].toInt() and 0xFF) or ((reply[1].toInt() and 0xFF) shl 8) else reply[0].toInt() and 0xFF
}
