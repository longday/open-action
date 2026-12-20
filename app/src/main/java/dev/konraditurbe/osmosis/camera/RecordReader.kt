package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.net.DumlTransport.Companion.u32le

internal class RecordReader(private val log: (String) -> Unit) {
    /**
     * Build one [CameraFile] from its media-path field. The base name is the last path component; the
     * thumbnail (`1a…02`) and the extension (`0d`) are found by walking the record window `[lo,hi)`
     * and matching *this* base — field order varies across the line (name before path on the Nano,
     * after it on the Xtra), so association is by trailing base, not position.
     */
    fun resolveRecord(bytes: ByteArray, mediaDir: String, lo: Int, hi: Int, selfPos: Int = -1): CameraFile {
        val base = mediaDir.substringAfterLast('/')      // e.g. DJI_20260721121344_0015_D_OP3

        // Thumbnail path: the 1a…02 field whose value ends with this base.
        var thumb: String? = null
        var t = lo
        while (t < hi) {
            val f = ListWire.readPathField(bytes, t, sub = 2, prefix = "MISC/")
            if (f != null && f.value.endsWith(base)) { thumb = f.value; break }
            t++
        }

        // Extension: the 0d filename field `<base>.<ext>` — read by its length, matched by base (no
        // pattern). A camera that omits the extension here simply yields "" (a visible gap, not a 404).
        var ext = ""; var proxyExt: String? = null
        var n = lo
        while (n < hi - 2) {
            if (bytes[n] == 0x0D.toByte()) {
                val len = bytes[n + 1].toInt() and 0xFF
                if (len > base.length && n + 2 + len <= bytes.size) {
                    val v = String(bytes, n + 2, len, Charsets.ISO_8859_1)
                    if (v.length > base.length + 1 && v.startsWith(base) && v[base.length] == '.') {
                        val e = v.substring(base.length + 1).uppercase()
                        if (e in VIDEO_EXTS || e in setOf("JPG", "JPEG", "DNG", "HEIC")) ext = e
                        else if (e in setOf("LRF", "LRV", "XRF")) proxyExt = e
                    }
                }
            }
            n++
        }

        // Every record — photo as well as video — hangs its handle off a marker at head+8. The marker's
        // first byte is the media type (`03` video, `00` photo) and its second is the star flag
        // (`ff` clear, `fe` set), so the four bytes run `[03|00] [ff|fe] 19 06`.
        //
        // This used to match `03 ff 19 06` only, on the belief that photos carried no handle. They do —
        // and because the scan runs forward, failing to match a photo's own marker meant running past it
        // into the NEXT record's, so a photo was handed a neighbouring file's handle. `0x00/0x28` takes
        // a handle rather than a path, so that does not fail: it deletes the wrong file. Verified
        // against Mimo manifests from a real Nano and Xtra — see PhotoHandleTest.
        var head = -1
        var m = lo
        // Stop at this record's OWN media path, not at the next record's.
        //
        // The marker precedes the path it belongs to, and [hi] deliberately reaches into the next
        // record so the other fields can be found. For a body whose photo records carry no marker at
        // all — a Pocket 3 — scanning that far forward walks past the photo's path and matches the
        // NEXT record's marker, handing the photo a video's handle. That looked like the camera
        // reusing handles; it was us reading across a record boundary. It also cost the video: the
        // collision guard then refuses to delete BOTH files, so a real video became undeletable
        // because a photo borrowed its handle.
        val markerEnd = if (selfPos in (lo + 1)..hi) selfPos else hi
        while (m < markerEnd - 4) {
            val kind = bytes[m].toInt() and 0xFF
            val star = bytes[m + 1].toInt() and 0xFF
            if ((kind == 0x03 || kind == 0x00) && (star == 0xFF || star == 0xFE) &&
                bytes[m + 2] == 0x19.toByte() && bytes[m + 3] == 0x06.toByte() && m >= 8
            ) { head = m - 8; break }
            m++
        }
        // A video whose guard byte the scan does not accept: anchor on the tag's FIXED position instead,
        // the one [mediaType] and [handleCandidate] read. The chapters of a looping recording come back
        // from a group-expand as `03 f2 19 06`, path immediately after the tag — the scan missed all
        // six, and every chapter decoded with no size, duration or resolution (nano_loop_expand.bin).
        // Video only (`03` before the guard byte), so a still's handle still has to pass the fit.
        if (head < 0 && ext in VIDEO_EXTS && selfPos >= 21 && selfPos <= bytes.size &&
            bytes[selfPos - 7] == 0x19.toByte() && bytes[selfPos - 6] == 0x06.toByte() &&
            bytes[selfPos - 9] == 0x03.toByte()
        ) head = selfPos - 17
        val hasMarker = head >= 0
        val isVideo = ext in VIDEO_EXTS

        // Photos carry no `03 ff 19 06` head; their size + pixel dimensions hang off their own
        // `[ff|fe] 19 06` marker — size @ marker-14, width/height @ marker+58/+62, all u32-LE. RE'd
        // against ground truth (moov/HTTP/JPEG bounds) over a controlled clip+photo set.
        var photoSize = 0L; var photoRes: String? = null
        if (!isVideo) {
            // The `19 06` pair sits at a FIXED position — seven bytes before the record's own path
            // field — so read it there rather than scanning for it. Scanning needs a byte to match on,
            // and the only candidate is the one before the tag, which is `ff`/`fe` on some bodies but
            // `f6` (still) or `c7` (panorama) on a Pocket 3. Failing to match ran the scan into the
            // NEXT record and read its size: a photo followed by a video reported the video's byte
            // count exactly, and a photo followed by another photo reported nothing. Same overrun as
            // the delete handle had.
            val fixed = selfPos - 7
            if (selfPos >= 21 && fixed + 1 < bytes.size &&
                bytes[fixed] == 0x19.toByte() && bytes[fixed + 1] == 0x06.toByte()
            ) {
                photoSize = u32le(bytes, fixed - 14)
                if (base.startsWith("DJI_") && fixed + 66 <= bytes.size) {
                    val w = u32le(bytes, fixed + 58).toInt(); val h = u32le(bytes, fixed + 62).toInt()
                    if (w in 1..60000 && h in 1..60000) photoRes = "${w}x${h}"
                }
            }
            var q = lo
            while (photoSize == 0L && q < markerEnd - 3) {
                if ((bytes[q] == 0xFF.toByte() || bytes[q] == 0xFE.toByte()) &&
                    bytes[q + 1] == 0x19.toByte() && bytes[q + 2] == 0x06.toByte()
                ) {
                    val mk = q + 1                                   // index of the 19 06 pair
                    if (mk >= 14) photoSize = u32le(bytes, mk - 14)  // size is pre-marker → both layouts
                    // Pixel W×H sit AFTER the marker — only in the DJI-proper (Nano) layout. The CAM_
                    // family (Xtra/Action) put the path there, so leave it null → the preview falls back
                    // to decoding the JPEG bounds.
                    if (base.startsWith("DJI_") && mk + 66 <= bytes.size) {
                        val w = u32le(bytes, mk + 58).toInt(); val h = u32le(bytes, mk + 62).toInt()
                        if (w in 1..60000 && h in 1..60000) photoRes = "${w}x${h}"
                    }
                    break
                }
                q++
            }
        }

        val path = if (ext.isNotEmpty()) "$mediaDir.$ext" else mediaDir
        val thumbPath = (thumb ?: mediaDir.replaceFirst("DCIM/", "MISC/THM/")) + ".scr"
        val handle = if (hasMarker) u32le(bytes, head) else 0L
        // Media byte size = u32-LE at head-4 (marker-12) for video; photos read it off their own marker
        // (above). Ground-truth-verified byte-exact against the SD card (video) and HTTP (photo).
        val size = if (isVideo && hasMarker && head >= 4) u32le(bytes, head - 4) else photoSize
        // Bounded at the NEXT record's head, for the same reason the handle scan is bounded:
        // [fpsInRange] keeps the LAST rational it finds and [hi] reaches into the next record, so a
        // clip whose neighbour was shot at a different frame rate reported the neighbour's rate.
        //
        // The ceiling has to be the next head rather than this record's own path, because the two
        // field orders disagree about where the path sits: the DJI_ family writes
        // `head · enum block · filename · media path`, the CAM_ family `head · media path · enum
        // block · filename`. Only "somewhere before the next record starts" is true of both.
        val fps = if (isVideo && hasMarker) fpsInRange(bytes, head, nextHead(bytes, head, hi)) else null
        // Video duration in whole seconds = u16-LE at **marker-4** (= head+4), immediately before the
        // frameRate/resolution codes: `… [dur:u16-LE][fps:u8][res:u8] 03 ff 19 06 …`. Universal —
        // ground-truthed 16/16 on the Nano and 3/3 on the Xtra (incl. a 75 s clip). NB the Nano also
        // mirrors it at marker+26; that copy does NOT exist on the CAM_ family, so read it here.
        val durationSec = if (isVideo && hasMarker && head + 6 <= bytes.size)
            (bytes[head + 4].toInt() and 0xFF) or ((bytes[head + 5].toInt() and 0xFF) shl 8) else 0
        // ⭐ starTag and the resolution index, both u8, ground-truth-verified against the SD card.
        // The star byte sits 9 bytes past the record's `[ff|fe] 19 06` marker (videos use `03 ff 19 06`,
        // photos a `fe 19 06` variant); the resolution index is at marker-1 (video header only).
        // Prefer the signature read where the record has one: it is the only thing that works on a
        // body whose stills carry no marker, and it agreed with the marker read everywhere both fired.
        val starred = starFlagBySignature(bytes, selfPos.takeIf { it >= 0 } ?: lo, hi)
            ?: starFlag(bytes, lo, hi)
        val resIndex = if (isVideo && hasMarker && head + 7 < bytes.size)
            bytes[head + 7].toInt() and 0xFF else -1
        val resolution = if (resIndex >= 0) resolutionForIndex(resIndex) else photoRes
        // An unmapped code is the only thing standing between a clip and its resolution label, and
        // until now it was invisible: the record decoded fine, the field just came out null. Name it,
        // so one connect to a body shooting an unlisted format is enough to extend the table.
        if (resIndex >= 0 && resolution == null) log("datalink: video format index $resIndex not mapped")
        // Media type: the byte before the constant `19 06` tag, which sits at mediaPath-13. Read only
        // when that tag is actually there, so a record shaped differently yields -1 rather than
        // whatever byte happens to precede the path. 0x00 still, 0x03 video, 0x04 panorama.
        // selfPos is the start of the path FIELD (`1a <len> 00 00 00 <sub>`), so the path text begins six
        // bytes later and the tag lands at selfPos-7.
        val mediaType = if (selfPos >= 9 && selfPos <= bytes.size &&
            bytes[selfPos - 7] == 0x19.toByte() && bytes[selfPos - 6] == 0x06.toByte()
        ) bytes[selfPos - 9].toInt() and 0xFF else -1
        // The handle at the marker's FIXED position — `u32-LE` at `(19 06) − 10`, the same tag
        // [mediaType] reads. Unlike the scan above this needs no guard byte to match and cannot run
        // into the next record, so it finds the stills a Pocket 3 writes with `f6`/`c7` guard bytes
        // that the scan rejects. Untrusted here: [withCmdHandles] promotes it only where the
        // independent base+step fit agrees.
        val handleCandidate =
            if (selfPos >= 17 && selfPos <= bytes.size &&
                bytes[selfPos - 7] == 0x19.toByte() && bytes[selfPos - 6] == 0x06.toByte()
            ) u32le(bytes, selfPos - 17) else 0L
        return CameraFile(
            path = path, thumbPath = thumbPath, storage = 0,
            resLabel = fps?.let { "${it}fps" }, proxyPath = proxyExt?.let { "$mediaDir.$it" },
            handle = handle, sizeBytes = size, starred = starred, resolution = resolution,
            durationSec = durationSec, mediaType = mediaType, handleCandidate = handleCandidate,
        )
    }

    /**
     * ⭐ favourite flag: the byte 9 past the record's `[ff|fe] 19 06` marker, 1 when starred.
     *
     * **Only trusted when it actually reads as a boolean.** That offset is a real flag on the Nano —
     * `nano_delete.bin`, captured while favourites were being tested, splits 19 zeros to 26 ones — but
     * on an Xtra the same offset lands on a *length* byte: its records run `1a <len> 00 00 00 01
     * DCIM/…`, so the byte reads 44 or 48, the length of the path that follows. Those records simply
     * carry a different field order, and reading a length as a flag is how a "starred" badge could
     * appear on every file at once. Anything other than 0 or 1 means the layout is not the one this
     * offset was derived from, so say "not starred" rather than guess.
     *
     * ⚠️ This offset alone would mean no favourite survives a re-list on that family. It does not,
     * because [starFlagBySignature] runs first and an Xtra record does carry [STAR_SIG] — see there.
     * This function is the fallback for the bodies that have no signature (Nano, Action 6), where
     * the marker read is the correct one.
     */
    private fun starFlag(bytes: ByteArray, lo: Int, hi: Int): Boolean {
        var q = lo
        while (q < hi - 9) {
            if ((bytes[q] == 0xFF.toByte() || bytes[q] == 0xFE.toByte()) &&
                bytes[q + 1] == 0x19.toByte() && bytes[q + 2] == 0x06.toByte()
            ) return (bytes[q + 9].toInt() and 0xFF) == 1   // strictly 1; 44/48 on an Xtra is a length
            q++
        }
        return false
    }

    /**
     * The favourite flag as a Pocket 3 writes it: a `00`/`01` byte after a fixed 12-byte signature.
     *
     * The marker-relative read above cannot work on this body. It anchors on `[ff|fe] 19 06`, and a
     * Pocket 3 **still** carries no such marker at all — so a favourited photo could never show a heart,
     * whatever offset was used. This anchors on [STAR_SIG] instead, which sits *after* the record's own
     * media path and is present once per record whatever the media type.
     *
     * Established by a controlled A/B on one card, camera in hand (2026-08-17): two dumps of the same
     * nine files, differing in exactly three bytes, and all three were the favourites that had been
     * changed between them — one video cleared, one video and one **photo** set. Eighteen records
     * across the two dumps, every one agreeing with the camera's own gallery.
     *
     * **Not Pocket 3 only — this is what reads an Xtra's favourites too.** The signature is present
     * once per record in both Xtra fixtures (13 in `xtra_13.bin`, 44 in `xtra_delete.bin`, matching
     * their record counts), and the byte after it is strictly `00`/`01` there — never the 44/48 path
     * length that makes the marker offset in [starFlag] unusable on that family. `xtra_delete.bin`
     * carries five favourites that read cleanly. Confirmed on an Xtra Edge Pro in hand (2026-08-30):
     * hearts set on the camera survive a re-list.
     *
     * The Nano and Action 6 carry no signature at all (zero hits across `nano_45.bin`, `nano_delete.bin`
     * and `oa6_sd_3.bin`), which is why the [starFlag] fallback stays.
     */
    private fun starFlagBySignature(bytes: ByteArray, lo: Int, hi: Int): Boolean? {
        var q = lo
        val end = minOf(hi, bytes.size - STAR_SIG.size - 1)
        while (q <= end) {
            var k = 0
            while (k < STAR_SIG.size && bytes[q + k] == STAR_SIG[k]) k++
            if (k == STAR_SIG.size) return (bytes[q + STAR_SIG.size].toInt() and 0xFF) == 1
            q++
        }
        return null
    }

    /** See [starFlagBySignature]. Constant across every Pocket 3 record dumped, once per record. */
    private val STAR_SIG = byteArrayOf(
        0x1b, 0x0a, 0x00, 0x00, 0x00, 0x02, 0x02, 0x01, 0x14, 0x02, 0x15, 0x03,
    )

    /**
     * Where the record after the one at [head] begins, or [hi] if there is no other in range.
     *
     * The record marker `[00|03][ff|fe] 19 06` sits at `head + 8`, so the next occurrence of it marks
     * the next record — the only boundary that holds whichever order a body writes its fields in.
     */
    private fun nextHead(bytes: ByteArray, head: Int, hi: Int): Int {
        var m = head + 9                                    // past this record's own marker
        val stop = minOf(hi, bytes.size) - 4
        while (m < stop) {
            val kind = bytes[m].toInt() and 0xFF
            val star = bytes[m + 1].toInt() and 0xFF
            if ((kind == 0x03 || kind == 0x00) && (star == 0xFF || star == 0xFE) &&
                bytes[m + 2] == 0x19.toByte() && bytes[m + 3] == 0x06.toByte()
            ) return m - 8
            m++
        }
        return hi
    }

    companion object {
        val VIDEO_EXTS = setOf("MP4", "MOV", "OSV", "INSV")

        /**
         * The manifest resolution byte (`marker-1`) is a **DJI-wide video-format index** (the Nano and
         * the Xtra/Action-5 emit the same codes for the same sizes — 95=2.7K 4:3, 103=4K 4:3), *not* the
         * drone record's resolution code (whose codes only partially/coincidentally overlap — see
         * `DcfRecords.droneResolution`). This map is built empirically from clips cross-referenced against
         * the SD card. Unknown → null → the app falls back to the MP4 `moov`.
         */

        internal fun resolutionForIndex(code: Int): String? = when (code) {
            10 -> "1920x1080"  // 0x0A  1080p 16:9  (Xtra-verified)
            12 -> "1920x1440"  // 0x0C  1080p 4:3
            16 -> "3840x2160"  // 0x10  4K 16:9
            45 -> "2688x1512"  // 0x2D  2.7K 16:9
            66 -> "1080x1920"  // 0x42  1080p 9:16 vertical
            67 -> "1512x2688"  // 0x43  2.7K 9:16 vertical
            95 -> "2688x2016"  // 0x5F  2.7K 4:3
            103 -> "3840x2880" // 0x67  4K 4:3
            105 -> "1080x1080" // 0x69  1080p 1:1
            106 -> "2160x2160" // 0x6A  2160p 1:1
            107 -> "3072x3072" // 0x6B  3K 1:1
            108 -> "1728x3072" // 0x6C  3K 9:16 vertical
            125 -> "3840x3840" // 0x7D  4K 1:1 aka OpenGate
            else -> null
        }

        /** Scan [start,end) for the fps rational (num/den, den ∈ {1000,1001}); takes the last match, which
         *  is the one nearest the filename — i.e. this record's own enum block. See [fpsFor] for the format. */
        fun fpsInRange(bytes: ByteArray, start: Int, end: Int): Int? {
            var fps: Int? = null
            var i = maxOf(0, start)
            val stop = minOf(end, bytes.size) - 8
            while (i <= stop) {
                val den = u32le(bytes, i + 4)
                if (den == 1000L || den == 1001L) {
                    val num = u32le(bytes, i)
                    if (num in 20_000L..250_000L) fps = Math.round(num.toDouble() / den).toInt()
                }
                i++
            }
            return fps
        }
    }
}
