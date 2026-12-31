package io.longday.openaction.camera

import io.longday.openaction.net.DumlTransport.Companion.hex
import java.io.ByteArrayOutputStream
import java.util.SortedMap

internal object ListWire {
    // Request counters we put at byte 4 of each 0x00/0x26, echoed back at sub-header byte 4 of every
    // 0x00/0x27 chunk answering it. Counter 1 is the SD query, counter 2 the internal one; each carries
    // its store's newest-page selector on the first load and that store's page cursor thereafter.
    val SD_QUERY_CTR = 1
    val INTERNAL_QUERY_CTR = 2
    // The SD query's transfer control frames, both carrying its counter at byte 4. They are the `0x4a`
    // family a drone uses (DroneManifest.listAck / transferGo, pinned there against DJI Fly's bytes):
    // `4A 04` releases a transfer, `4A 02` answers a state frame raised before any data.
    internal val SD_RELEASE = hex("4a040e1001000000000001000000")
    internal val SD_PROCEED = hex("4a020f100100000000000000000000")
    /** The release and proceed frames for request [ctr]: the SD ones with that counter at byte 4. */
    internal fun listRelease(ctr: Int) = SD_RELEASE.copyOf().also { it[4] = ctr.toByte() }
    internal fun listProceed(ctr: Int) = SD_PROCEED.copyOf().also { it[4] = ctr.toByte() }

    fun listCmd(ctr: Int, cursor: Long, pageSize: Int): ByteArray =
        hex("4a002a10010000000000010000002d000d0100ffffffffffffffff000100000000000000000000000000").also {
            it[4] = ctr.toByte()
            it[14] = pageSize.toByte()
            it[10] = (cursor and 0xFF).toByte()
            it[11] = ((cursor ushr 8) and 0xFF).toByte()
            it[12] = ((cursor ushr 16) and 0xFF).toByte()
            it[13] = ((cursor ushr 24) and 0xFF).toByte()
        }

    /** The group-expand request: grid template with the group handle (bytes 10-13), a generous frame
     *  limit (byte 14) and "group mode" (byte 16 = 0x10, vs 0x0d for the full list). */
    fun groupCmd(ctr: Int, handle: Long, count: Int): ByteArray =
        hex("4a002a10190000000000804710400600100100ffffffffffffffff000100000000000000000000010000").also {
            it[4] = ctr.toByte()
            it[10] = (handle and 0xFF).toByte()
            it[11] = ((handle ushr 8) and 0xFF).toByte()
            it[12] = ((handle ushr 16) and 0xFF).toByte()
            it[13] = ((handle ushr 24) and 0xFF).toByte()
            it[14] = count.toByte()
        }

    /**
     * Count distinct media-path fields in a byte range by structure — the same `1a … 00 00 00 01`
     * "DCIM/" TLV [decodeComposite] anchors on, read by length. Used to gauge list growth while paging
     * and to vet reassembly, so it must not depend on any naming pattern: a custom Folder/File prefix
     * still counts because the whole path string is read, not matched.
     */
    fun countMediaPaths(bytes: ByteArray): Int {
        val seen = HashSet<String>()
        var i = 0
        while (i < bytes.size) {
            val f = readPathField(bytes, i, sub = 1, prefix = "DCIM/")
            if (f != null) { seen.add(f.value); i = f.end } else i++
        }
        return seen.size
    }

    /**
     * The file list streams back as many DUML frames (cmdset 0x00 / cmd 0x26). Concatenating the raw
     * datagrams leaves each frame's 11-byte header + 2-byte CRC spliced into the byte stream, so any
     * DCIM path that straddles a frame boundary gets those bytes injected mid-string and the file
     * silently drops out of the grid — non-deterministically, depending on which record lands on a
     * boundary. Re-stitch just the 0x00/0x26 payloads, in order, so the manifest is contiguous before
     * we decode it. Walks the whole blob (not per-datagram) so a frame split across two UDP packets is
     * still reassembled.
     */
    fun manifestBytes(raw: ByteArray, requestCtr: Int? = null): ByteArray {
        // The file list streams back as DUML data frames (cmd 0x00/0x27) whose payload is
        //   [10-byte sub-header][chunk]:  4A 01 .. .. <seq:u16le @6> 00 00, then the chunk bytes.
        // byte1==0x01 marks a data chunk; the control frames (4A 04.. start / 4A 03.. end) are 10
        // bytes of sub-header with no chunk. The chunks reassemble into the real manifest, which opens
        // with a u32-LE file count. We must strip the sub-header before concatenating — otherwise a
        // record whose path straddles a frame boundary gets those 10 bytes injected mid-path
        // (e.g. "DCIM/DJI_" + "J….001/…") and silently drops from the grid. Concatenate in arrival
        // order (not seq-sorted): on multi-page lists the seq counter restarts per page.
        val out = ByteArrayOutputStream()
        var i = 0
        while (i + 13 <= raw.size) {
            if ((raw[i].toInt() and 0xFF) != 0x55) { i++; continue }
            val len = ((raw[i + 1].toInt() and 0xFF) or ((raw[i + 2].toInt() and 0xFF) shl 8)) and 0x3FF
            if (len < 13 || i + len > raw.size) { i++; continue }
            // Match on the frame's DUML command, not on its payload prefix. The 11-byte header is
            // [55][len:2][crc8][target:2][id:2][type][set][cmd], so the command is right here — there
            // was never a reason to guess from the body. `4A 01` alone also matches subscription state,
            // which is why raising paramSubs to Mimo's 54 keys drowned the media stream in parameter
            // names (see paramSubs). Verified against the captures: in nano_45.bin and xtra_13.bin
            // every `4A 01` chunk arrives on 0x00/0x27 and nothing else does.
            val cmdSet = raw[i + 9].toInt() and 0xFF
            val cmdId = raw[i + 10].toInt() and 0xFF
            val plStart = i + 11; val plLen = len - 13
            // Sub-header byte 4 echoes the counter from the request that asked for this chunk (our
            // requests put it at the same offset). That is what lets one blob be split back into the
            // per-store answers it actually contains — see [collectStores].
            val ctrOk = requestCtr == null || (plLen > 10 && (raw[plStart + 4].toInt() and 0xFF) == requestCtr)
            if (cmdSet == 0x00 && cmdId == 0x27 && ctrOk &&
                plLen > 10 && (raw[plStart].toInt() and 0xFF) == 0x4A && (raw[plStart + 1].toInt() and 0xFF) == 0x01
            ) out.write(raw, plStart + 10, plLen - 10) // drop the 10-byte sub-header, keep the chunk
            i += len
        }
        val bytes = out.toByteArray()
        // A per-counter slice is a subset by construction, so the whole-blob comparison below would
        // always reject it. Callers handle an empty slice themselves.
        if (requestCtr != null) return bytes
        // Guard: only use the reassembled stream if it carries at least as many intact media-path
        // fields as the raw blob, so a model that streams the list some other way falls back to the
        // old whole-blob parse. (A path split across a frame boundary won't parse as a field, which is
        // exactly the straddling case reassembly fixes.)
        return if (countMediaPaths(bytes) >= countMediaPaths(raw) && bytes.isNotEmpty()) bytes else raw
    }

    /** A length-delimited CompositePack field: its ASCII value and the offset just past it. */
    class TlvField(val value: String, val end: Int)

    /**
     * Read a **path** field at [i] if one starts there: `1a [total:u8] 00 00 00 [sub:u8] <ascii>`,
     * where the ASCII value is `total-6` bytes (total counts the 6-byte header). Returns the value +
     * end offset only when the sub-type matches and the value is printable and carries [prefix]
     * (`DCIM/` for media, `MISC/` for the thumb). Pure tag→length→value; no content pattern.
     */
    fun readPathField(bytes: ByteArray, i: Int, sub: Int, prefix: String): TlvField? {
        if (i + 6 > bytes.size || bytes[i] != 0x1A.toByte()) return null
        if (bytes[i + 2] != 0.toByte() || bytes[i + 3] != 0.toByte() || bytes[i + 4] != 0.toByte()) return null
        if ((bytes[i + 5].toInt() and 0xFF) != sub) return null
        val slen = (bytes[i + 1].toInt() and 0xFF) - 6
        if (slen < prefix.length || i + 6 + slen > bytes.size) return null
        val s = String(bytes, i + 6, slen, Charsets.ISO_8859_1)
        return if (s.startsWith(prefix) && s.all { it.code in 0x20..0x7E }) TlvField(s, i + 6 + slen) else null
    }

    /**
     * Does a reassembled per-store manifest carry the `0c 01` end-of-list TLV? It sits immediately
     * before a record's `0d` name field (`… 13 00 | 0c 01 | 0d <len> <name>`), so the three-byte run
     * `0c 01 0d` is the test. Present in every captured final page (xtra_13, oa4_6, oa6_*, op3_*),
     * absent in every captured full page (nano_45, oa4_45, op4_45).
     */
    internal fun hasEndMarker(bytes: ByteArray): Boolean {
        for (i in 0 until bytes.size - 2)
            if (bytes[i] == 0x0C.toByte() && bytes[i + 1] == 0x01.toByte() && bytes[i + 2] == 0x0D.toByte()) return true
        return false
    }

    /**
     * Tally the `0x00/0x27` reply frames in a collected blob by sub-header byte 4 (the request counter
     * the camera echoes) and by `4A` subtype, e.g. `ctr1={start=1,data=0,end=1} ctr2={…}`.
     *
     * Diagnostic only. It answers the one question the per-store split cannot: whether a store that
     * decoded to zero files was *answered* with zero, or never answered at all. See [collectStores] for
     * how to read the output.
     */
    fun chunkCensus(raw: ByteArray): String {
        val tally = chunkTally(raw)
        if (tally.isEmpty()) return "none"
        fun name(sub: Int) = when (sub) { 0x04 -> "start"; 0x01 -> "data"; 0x03 -> "end"; else -> "sub$sub" }
        return tally.entries.joinToString(" ") { (ctr, subs) ->
            "ctr$ctr={" + subs.entries.joinToString(",") { (s, n) -> "${name(s)}=$n" } + "}"
        }
    }

    /**
     * Has the camera closed every answer in [raw]? A counter is closed when it sent its `4A 03` end
     * frame, or when it opened (`4A 04`) and never sent a data chunk — that is how a store with nothing
     * on it answers (`ctr1={start=1}` on a Nano with no card, in both raw fixtures), and no end frame
     * ever follows. Every counter seen must be closed, and so must each [required] one (a query the
     * camera has not even started answering is not closed). At least one counter must have carried
     * data. The end frame is the camera's own completion signal; a collector that stops on a quiet gap
     * instead can hand back a page missing its last chunks.
     */
    internal fun streamsEnded(raw: ByteArray, vararg required: Int): Boolean {
        val tally = chunkTally(raw)
        if (tally.values.none { (it[0x01] ?: 0) > 0 }) return false
        fun closed(ctr: Int): Boolean {
            val subs = tally[ctr] ?: return false
            return (subs[0x03] ?: 0) > 0 || ((subs[0x04] ?: 0) > 0 && (subs[0x01] ?: 0) == 0)
        }
        return required.all { closed(it) } && tally.keys.all { closed(it) }
    }

    /** `0x00/0x27` reply frames in [raw] by request counter, then by `4A` subtype (0x04 start · 0x01 data · 0x03 end). */
    fun chunkTally(raw: ByteArray): SortedMap<Int, MutableMap<Int, Int>> {
        val tally = sortedMapOf<Int, MutableMap<Int, Int>>()
        var i = 0
        while (i + 13 <= raw.size) {
            if ((raw[i].toInt() and 0xFF) != 0x55) { i++; continue }
            val len = ((raw[i + 1].toInt() and 0xFF) or ((raw[i + 2].toInt() and 0xFF) shl 8)) and 0x3FF
            if (len < 13 || i + len > raw.size) { i++; continue }
            val plStart = i + 11
            if ((raw[i + 9].toInt() and 0xFF) == 0x00 && (raw[i + 10].toInt() and 0xFF) == 0x27 &&
                len - 13 >= 10 && (raw[plStart].toInt() and 0xFF) == 0x4A
            ) {
                val ctr = raw[plStart + 4].toInt() and 0xFF
                val sub = raw[plStart + 1].toInt() and 0xFF
                tally.getOrPut(ctr) { sortedMapOf() }.merge(sub, 1, Int::plus)
            }
            i += len
        }
        return tally
    }

    /** Visit every `0x00/0x27` `4A` frame in [raw] from offset [from] on, in arrival order, by payload offset. */
    inline fun forEachListFrame(raw: ByteArray, from: Int = 0, visit: (payloadAt: Int) -> Unit) {
        var i = from
        while (i + 13 <= raw.size) {
            if ((raw[i].toInt() and 0xFF) != 0x55) { i++; continue }
            val len = ((raw[i + 1].toInt() and 0xFF) or ((raw[i + 2].toInt() and 0xFF) shl 8)) and 0x3FF
            if (len < 13 || i + len > raw.size) { i++; continue }
            if ((raw[i + 9].toInt() and 0xFF) == 0x00 && (raw[i + 10].toInt() and 0xFF) == 0x27 &&
                len - 13 >= 10 && (raw[i + 11].toInt() and 0xFF) == 0x4A
            ) visit(i + 11)
            i += len
        }
    }

    /**
     * Where the camera is in answering request [ctr] — see [Answer].
     *
     * The last data chunk carries `0x1000` in the sub-header's `u16` at `+2`. It is set on the final
     * chunk of both raw captures (`nano_45.bin`, `xtra_13.bin`) and on no other, and it alone closes an
     * answer here. A `4A 03` state frame does not, wherever it falls: with no data before it the camera
     * is waiting, and after some data it may be the end or a frame raised mid-stream. [stepTransfer]
     * adds the header's record count, and a stream that loses its final chunk ends on going quiet.
     */
    internal fun answerState(raw: ByteArray, ctr: Int, from: Int = 0): Answer {
        var start = false; var state = false; var data = false; var closed = false
        forEachListFrame(raw, from) { p ->
            if ((raw[p + 4].toInt() and 0xFF) == ctr) when (raw[p + 1].toInt() and 0xFF) {
                0x04 -> start = true
                0x03 -> state = true
                0x01 -> { data = true; closed = closed || (raw[p + 3].toInt() and 0x10) != 0 }
            }
        }
        return when {
            data -> if (closed) Answer.DONE else Answer.STREAMING
            start -> Answer.EMPTY
            state -> Answer.WAITING
            else -> Answer.SILENT
        }
    }

    /**
     * The control frames (everything but data) the camera sent under request [ctr], as distinct
     * sub-headers with a count, e.g. `4a030a00010000000000×15`. Diagnostic only: the four bytes after
     * the counter are the transfer state, which a frame count alone does not show.
     */
    fun controlFrames(raw: ByteArray, ctr: Int): String {
        val seen = LinkedHashMap<String, Int>()
        forEachListFrame(raw) { p ->
            if ((raw[p + 4].toInt() and 0xFF) == ctr && (raw[p + 1].toInt() and 0xFF) != 0x01)
                seen.merge((p until p + 10).joinToString("") { "%02x".format(raw[it]) }, 1, Int::plus)
        }
        return seen.entries.joinToString(" ") { (frame, n) -> "$frame×$n" }.ifEmpty { "none" }
    }

    /** Distinct media paths seen so far — lets the collect loop stop once the list stops growing. */
    fun distinctPaths(blob: ByteArray): Int =
        countMediaPaths(manifestBytes(blob))
}
