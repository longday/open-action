package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.net.DumlTransport.Companion.u32le

internal class FlatManifestScrape(private val log: (String) -> Unit) {
    private val primaryExts = setOf("MP4", "MOV", "JPG", "JPEG", "DNG", "OSV", "INSV", "HEIC")
    private val proxyExts = setOf("LRF", "LRV")

    /** Fallback scrape: whole-blob regex, joining fields by filename base. No per-record structure or
     *  count check — used when [decodeManifest] can't validate the layout. Osmo Nano uses
     *  DCIM/DJI_001/DJI_…; 360 & Action 5 use CAM_. */
    fun parseFlat(bytes: ByteArray): List<CameraFile> {
        val text = String(bytes, Charsets.ISO_8859_1)
        val pathRe = Regex("""DCIM/(?:DJI|CAM)_\d{3}/(?:DJI|CAM)_\d{14}_\d{4}_D""")
        val nameRe = Regex("""(?:DJI|CAM)_\d{14}_\d{4}_D\.[A-Za-z0-9]{2,4}""")
        val bestExt = HashMap<String, String>()
        val proxyByBase = HashMap<String, String>() // base -> LRF/LRV proxy extension, if listed
        for (m in nameRe.findAll(text)) {
            val base = m.value.substringBeforeLast('.')
            val ext = m.value.substringAfterLast('.').uppercase()
            val cur = bestExt[base]
            if (cur == null || (ext in primaryExts && cur !in primaryExts)) bestExt[base] = ext
            if (ext in proxyExts) proxyByBase[base] = ext
        }
        val thumbRe = Regex("""MISC/THM/(?:DJI|CAM)_\d{3}/(?:DJI|CAM)_\d{14}_\d{4}_D(?:\.\w{2,4})?""")
        val thumbByBase = HashMap<String, String>()
        for (m in thumbRe.findAll(text)) {
            val v = m.value
            thumbByBase[v.substringAfterLast('/').substringBeforeLast('.')] =
                if (v.contains('.')) v else "$v.scr"
        }
        log("datalink: media exts=${bestExt.values.toSortedSet()} proxies=${proxyByBase.values.toSortedSet()}")
        return pathRe.findAll(text).map { it.value }.toSortedSet().map { p ->
            val base = p.substringAfterLast('/')
            val ext = bestExt[base]
            val mediaPath = ext?.let { "$p.$it" } ?: p
            val thumb = thumbByBase[base] ?: (p.replaceFirst("DCIM/", "MISC/THM/") + ".scr")
            val fps = if (ext in RecordReader.VIDEO_EXTS) fpsFor(bytes, "$base.$ext") else null
            val proxy = proxyByBase[base]?.let { "$p.$it" }
            val namePos = ext?.let { indexOf(bytes, "$base.$it".toByteArray(Charsets.ISO_8859_1)) } ?: -1
            val handle = if (namePos >= 0) handleForName(bytes, namePos) else 0L
            val sizeBytes = if (namePos >= 0) sizeForName(bytes, namePos, ext in RecordReader.VIDEO_EXTS) else 0L
            CameraFile(path = mediaPath, thumbPath = thumb, storage = 0,
                resLabel = fps?.let { "${it}fps" }, proxyPath = proxy, handle = handle, sizeBytes = sizeBytes)
        }
    }

    /**
     * The record encodes fps as a rational num/den (den ∈ {1000,1001}) shortly before the filename
     * field — 25000/1000 = 25, 30000/1001 = 29.97. That's the only reliable per-file metadata here:
     * pixel dimensions aren't stored, and the enum block can't separate 4K from 2.7K (both same
     * enums), so resolution is read from the MP4 moov instead.
     */
    private fun fpsFor(bytes: ByteArray, fileName: String): Int? {
        val idx = indexOf(bytes, fileName.toByteArray(Charsets.ISO_8859_1))
        if (idx < 0) return null
        return RecordReader.fpsInRange(bytes, idx - 220, idx)
    }

    /**
     * Position of a manifest record's **head** for the file whose name starts at [namePos], or -1.
     * Every record carries a constant marker `03 ff 19 06` at `head + 8`; the head holds the delete
     * **handle** (u32-LE at +0) and, for videos, the byte **size** (+38). We anchor on the marker
     * nearest *before* the filename — robust across the **Nano** (`DJI_`, 361-byte records, handles at
     * `0x40104000`+ stepping `0x40`) and the **Xtra / Action family** (`CAM_`, 272-byte records,
     * handles at `0x40040000`+ stepping `0x10`); the earlier `0x40`-aligned scan mis-read the Xtra
     * (whose handles aren't `0x40`-aligned) and grabbed a stray dword → the camera rejected it (0xd6).
     * Verified against a pcap: the three handles Mimo sent in a delete mapped to the three files that
     * then vanished, and on the Xtra the marker-derived handle deletes where the aligned one did not.
     */
    private fun recordStart(bytes: ByteArray, namePos: Int): Int {
        var i = minOf(namePos, bytes.size) - 4
        val lo = maxOf(0, namePos - 400)
        while (i >= lo) {
            if (bytes[i] == 0x03.toByte() && bytes[i + 1] == 0xFF.toByte() &&
                bytes[i + 2] == 0x19.toByte() && bytes[i + 3] == 0x06.toByte()) {
                return if (i - 8 >= 0) i - 8 else -1
            }
            i--
        }
        return -1
    }

    /** The delete handle (record head) for the file at [namePos], or 0 → non-deletable. */
    private fun handleForName(bytes: ByteArray, namePos: Int): Long {
        val p = recordStart(bytes, namePos)
        return if (p >= 0) u32le(bytes, p) else 0L
    }

    /** Full media byte size from the record (+38, u32-LE) — **video records only** (photos lay out
     *  differently); 0 when unavailable. Replaces an HTTP HEAD for the common case. */
    private fun sizeForName(bytes: ByteArray, namePos: Int, isVideo: Boolean): Long {
        if (!isVideo) return 0L
        val p = recordStart(bytes, namePos)
        return if (p >= 0 && p + 42 <= bytes.size) u32le(bytes, p + 38) else 0L
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
