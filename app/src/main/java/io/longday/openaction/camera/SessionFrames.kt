package io.longday.openaction.camera

import io.longday.openaction.net.DumlTransport.Companion.hex
import io.longday.openaction.net.DumlTransport.Companion.le32
import java.io.ByteArrayOutputStream
import java.util.TimeZone

internal object SessionFrames {
    /**
     * The status keys to subscribe to (`0x00/0x99`). Eight, deliberately — NOT Mimo's 54.
     *
     * Tried and reverted (2026-08-07). Mimo subscribes to 54 keys, so we matched it. The camera then
     * pushes state for all of them, and that push traffic arrives as `4A 01` data chunks on the SAME
     * stream the media manifest uses — so [manifestBytes] cannot filter it out and [decodeManifest] sees
     * a 35-70 KB blob of parameter names with no `DCIM/` paths in it at all. On an Xtra Edge Pro that
     * broke burst group-expand outright:
     *
     *     group-expand(inline) CAM_20260802162559_0057_D -> 0 frames (of 0)
     *     no CompositePack records - dumping manifest, falling back to flat scrape
     *     ...the dumped "manifest" contains camcap_photo_time_limited_burst_param...
     *
     * and each failure fell through to a fresh session, so it looped. With eight keys the push volume is
     * small enough not to swamp a manifest query. Raising this again needs [manifestBytes] to filter by
     * DUML cmd (0x00/0x27) rather than by the `4A 01` payload prefix alone.
     *
     * The frame FORMAT fix stays — see [subscription]; that one was real and is unrelated.
     */
    val paramSubs = listOf(
        "camcap_mode_profile", "camcap_video_format", "camcap_fov", "camcap_iso",
        "camcap_photo_storage_format", "camcap_color_mode", "cam_storage", "cam_status",
    )

    /**
     * `0x00/0x88` sub-command `0x17` — the app telling the camera it is still here, ASCII `APP` at bytes
     * 5-7. Sent at registration **and every ~1 s for the whole session**.
     *
     * The camera needs a periodic beat to keep serving a browsing client, and playback mode is what it
     * drops without one. We used to send `0x02/0x8E` ~3x/s, which knocked the camera OUT of playback —
     * not because the command is forbidden, but because it is a keyed parameter GET and polling one
     * while holding playback is what breaks the mode. (Mimo does send it, just not where we did: a
     * capture of it deleting on an **Xtra** carries 486 of them and never enters playback at all,
     * while the same operation on a **Nano** enters playback once and sends zero. Per model, not
     * universal.) Removing it left no beat at all, and the mode then fell over
     * about a second after being set, coming back only on our own 10 s re-assert — observed on hardware
     * as "appears, 1 s, disappears, 10 s later appears again". With this at 1 Hz, playback holds for the
     * whole session.
     *
     * 14 bytes, Mimo's shape. Ours was 15 with an extra `00` before the trailing `02`. Bytes 2-5 vary
     * between Mimo's own sends (46237c41 → a8237c41) so they carry a counter or timestamp we don't
     * model; a fixed value is accepted.
     *
     * Note for whoever picks this up: Mimo's 1 Hz 00/88 is actually a DIFFERENT sub-command —
     * `1a 00 00 00 01` / `1a 00 00 00 00`, 5 bytes — and it sends the `0x17` announce only twice, at
     * t=0.115 s and t=0.595 s. Beating the announce is therefore not what Mimo does; it simply works.
     * The `1a` beat is untried and is the more faithful thing to test.
     */
    val APP_PRESENCE = hex("170046237c415050000000000002")

    // Shared payloads: the transport only reads them.
    val PLAYBACK_ENTER = hex("01010001")
    val PLAYBACK_LEAVE = hex("01010000")

    fun appDeviceInfo(): ByteArray {
        // "\x00APP" + 37*00 + 02 + 8*00 + 02 08 + 10*00  (62 bytes) — mirrors file_list.py.
        val b = ByteArray(62)
        b[1] = 'A'.code.toByte(); b[2] = 'P'.code.toByte(); b[3] = 'P'.code.toByte()
        b[41] = 0x02; b[50] = 0x02; b[51] = 0x08
        return b
    }

    fun setTimePayload(nowMs: Long, tz: TimeZone): ByteArray {
        val nowSec = nowMs / 1000L
        val offMin = tz.getOffset(nowMs) / 60000                  // signed minutes east of UTC
        val tzId = tz.id.toByteArray(Charsets.US_ASCII)
        val b = ByteArrayOutputStream()
        b.write(0x01); b.write(0x00)
        for (k in 0 until 8) b.write(((nowSec ushr (k * 8)) and 0xFF).toInt())   // unix seconds, u64-LE
        b.write(offMin and 0xFF); b.write((offMin shr 8) and 0xFF)              // UTC offset (min), u16-LE
        b.write(tzId.size); b.write(tzId)
        return b.toByteArray()
    }

    /**
     * A `0x00/0x99` status subscription, byte-for-byte as Mimo sends it.
     *
     *     [02 02 00 00][subId u32-LE][00 00 00][innerLen u16-LE][nameLen u16-LE][name][00 00 00 00]
     *     innerLen = nameLen + 6                                  name is NOT padded
     *
     * Verified against three keys of different length in reference/captures/wifi/mimo_nano_delete.pcap
     * (`camcap_base` 30 B, `camcap_fov` 29 B, `camcap_video_format` 38 B) — the frame length tracks the
     * key length exactly, so there is no fixed-width field here.
     *
     * We previously padded every name to 20 bytes and carried an extra byte before it, which put the
     * name at offset 17 rather than 15 and made innerLen 26 for any short key. An Xtra accepts that and
     * pushes state anyway; a Nano is the reason to care, since it never sent us the per-store storage
     * frame (0x02/0xdc) that it does send Mimo.
     */
    fun subscription(name: String, subId: Int): ByteArray {
        val nameBytes = name.toByteArray(Charsets.US_ASCII)
        val innerLen = nameBytes.size + 6
        return byteArrayOf(0x02, 0x02, 0x00, 0x00) +
            le32(subId) + byteArrayOf(0, 0, 0) +
            byteArrayOf((innerLen and 0xFF).toByte(), ((innerLen shr 8) and 0xFF).toByte()) +
            byteArrayOf((nameBytes.size and 0xFF).toByte(), ((nameBytes.size shr 8) and 0xFF).toByte()) +
            nameBytes + byteArrayOf(0, 0, 0, 0)
    }
}
