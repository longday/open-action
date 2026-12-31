package io.longday.openaction.camera

import io.longday.openaction.net.DumlTransport.Companion.le32
import java.io.ByteArrayOutputStream
internal class MediaOps(private val host: SessionHost) {
    /**
     * Pull a video's highlight / moment marks (side-button presses) — DUML **0x02/0xff**, RE'd from an
     * Xtra pcap (ROADMAP #7). Inline on the live session first (the faithful seq window from #12 makes
     * that work); if the camera doesn't answer, **give up** rather than tear the session down. The marks
     * are decorative scrubber chapters, usually empty — not worth an 8 s fresh-session rebuild per
     * preview (which on a Nano returned `0 []` and re-entered playback) the way delete/pagination are.
     * Returns each mark's start time in **ms**, ascending; empty if none / no session. [handle] = the
     * video's manifest delete-handle. Off-UI.
     */
    fun getHighlights(handle: Long): List<Int> {
        if (handle == 0L) return emptyList()
        if (host.keepAliveOn) {
            val reply = host.runCommand(0x02, 0xFF, MediaCommands.highlightCmd(handle), receiverType = 0x01, receiverId = 0,
                timeoutMs = 4000)
            if (reply != null) return decodeHighlights("inline", handle, reply)
            // Give up rather than rebuild the session. Highlights are chapter marks on the scrubber —
            // decorative, and usually empty. The fallback below tears the live session down and re-opens
            // it, which on a Nano cost 8 s of churn per preview and re-entered playback mode, all to
            // return `0 []`. Pagination and delete earn that cost because nothing else can do their job;
            // this does not. A missing mark list just means no marks are drawn.
            host.log("datalink: highlights(inline) 0x${handle.toString(16)} — no reply; skipping " +
                "(not rebuilding a live session for chapter marks)")
            return emptyList()
        }
        val ip = host.peerIp ?: return emptyList()
        host.dropLiveSession()
        val marks = runCatching { freshSessionHighlights(ip, handle) }
            .getOrElse { host.log("datalink: highlights session error: ${it.message}"); emptyList() }
        host.resumeKeepAlive()
        return marks
    }

    private fun decodeHighlights(session: String, handle: Long, reply: ByteArray): List<Int> {
        val marks = MediaCommands.parseHighlights(reply)
        val status = reply.firstOrNull()?.toInt()?.and(0xff)
        val count = reply.getOrNull(13)?.toInt()?.and(0xff)
        host.log("datalink: highlights($session) 0x${handle.toString(16)} bytes=${reply.size} " +
            "status=${status ?: "unknown"} count=${count ?: "unknown"} decoded=${marks.size} $marks")
        return marks
    }

    private fun freshSessionHighlights(ip: String, handle: Long): List<Int> {
        if (!host.openAndRegister(ip, subscribe = false)) { host.log("datalink: highlights — fresh session open FAILED"); return emptyList() }
        host.sendDuml(0x02, 0x0c, SessionFrames.PLAYBACK_ENTER, receiverType = 0x01, receiverId = 0)   // enter playback mode
        host.recvAll(200)
        host.sendDuml(0x02, 0xFF, MediaCommands.highlightCmd(handle), receiverType = 0x01, receiverId = 0)
        var reply: ByteArray? = null
        val deadline = System.nanoTime() + 2_000_000_000L
        while (reply == null && System.nanoTime() < deadline) {
            reply = host.findReply(host.recvAll(200), 0x02, 0xFF)
            if (reply == null) host.sendAck()
        }
        // No leave here on purpose: the browse continues after this fresh session and the keep-alive is
        // about to resume. Dropping the camera out of playback between operations is what made
        // favourite/delete race and let a Pocket 3 fall back into capture mid-transfer.
        if (reply != null) return decodeHighlights("fresh", handle, reply)
        host.log("datalink: highlights(fresh) 0x${handle.toString(16)} — no reply")
        return emptyList()
    }

    /**
     * Delete files by their manifest [handles] (DUML **0x00/0x28** — the file-management cmdset, same
     * one the list `0x00/0x26` lives in; reverse-engineered from a Mimo↔Nano pcap). Returns the reply
     * status word (**0x0000 = OK**), or null on failure/timeout. **Irreversible on the SD card** — the
     * caller must confirm intent and pass only handles it means to destroy. MEDIA_PROTOCOL.md §2.
     *
     * Runs in a **fresh registered session**: the browse keep-alive loop advances our `udpSeq` past
     * the window the camera will accept, and while reads (the list) still get answered, writes get
     * silently dropped. So we tear the keep-alive session down and re-open exactly like the list fetch
     * ([host.openAndRegister]) — the one path the camera reliably accepts — issue the delete there, then
     * keep that session for browse. Call on a background thread (blocks ~9 s, the re-handshake cost).
     */
    fun deleteFiles(handles: List<Long>): Int? {
        if (handles.isEmpty()) return null
        host.refreshSessionForWrite("delete")
        val payload = MediaCommands.deletePayload(handles, delCounter++)

        // Inline on the live session first (#12). For a DESTRUCTIVE op a landed reply is authoritative —
        // we return it as-is and never re-issue via the fallback (which could delete twice / report a stale
        // "no such handle" on an already-deleted file). Only a genuine no-reply falls through.
        if (host.keepAliveOn) {
            // Re-assert playback FIRST. Hardware finding: a delete is only answered while the camera is
            // actually in playback. The one delete that ever came back inline was issued 5 s after the
            // mode was set; every one issued minutes later got no reply at all and fell to the verify
            // re-list. Queued via host.runCommand so it goes out on the keep-alive thread (see
            // host.enterPlaybackConfirmed for why that matters), and cheap enough to pay before every delete.
            host.runCommand(0x02, 0x0C, SessionFrames.PLAYBACK_ENTER, receiverType = 0x01, receiverId = 0, timeoutMs = 1500)
            host.log("datalink: DELETE(inline) 0x00/0x28 n=${handles.size}")
            // 10 s, not the 2500 ms default. An Xtra Edge Pro answered a delete at +6.9 s with status
            // 0x0000 — long after the default gave up — so the reply WAS coming and we threw it away,
            // then paid for a verify re-list on every single delete. Waiting is cheap here; the fallback
            // tears the session down, and a delete is a deliberate, one-at-a-time act anyway.
            val reply = host.runCommand(0x00, 0x28, payload, receiverType = 0x01, receiverId = 0,
                timeoutMs = 10_000)
            if (reply != null) {
                val status = MediaCommands.replyStatus(reply)
                host.log("datalink: DELETE(inline) status=0x%04x".format(status))
                return status
            }
            // A missing reply does NOT mean a missing delete. Observed on an Xtra Edge Pro: the inline
            // request landed and the file was removed from the card, only the reply never matched — and
            // the old fallback then re-sent the same handle to a camera that had already freed it,
            // which answered 0xd6 ("no such handle") and made a completed delete report as a failure.
            //
            // Re-issuing is not merely wrong, it is dangerous: these cameras REUSE file numbers, and a
            // handle is a function of the number, so the same handle can address a *different, newer*
            // file minutes later. Verify by listing instead — reading is safe, deleting twice is not.
            host.log("datalink: DELETE(inline) no reply — the delete may still have landed; verifying by re-listing")
            return verifyDeleted(handles)
        }

        // No live session to go inline on: a fresh registered session is the only route (pre-#12 path).
        val ip = host.peerIp ?: return null
        host.dropLiveSession()
        val status = runCatching { freshSessionDelete(ip, payload) }
            .getOrElse { host.log("datalink: delete session error: ${it.message}"); null }
        host.resumeKeepAlive()
        return status
    }

    /**
     * Did [handles] actually go? Re-lists in a fresh session and looks for them.
     *
     * `0` (the camera's own OK status) when none of them come back, `null` — "no confirmation" — when
     * any still does or the listing fails. Deliberately never re-sends the delete; see [deleteFiles].
     *
     * Caveat worth knowing: the list is the newest page, so a handle that was already off it reads as
     * absent. The cost of that is a grid cell disappearing for a file that survived, which a refresh
     * corrects — as against re-issuing a delete, whose cost is a destroyed file.
     */
    private fun verifyDeleted(handles: List<Long>): Int? {
        val ip = host.peerIp ?: return null
        host.dropLiveSession()
        val files = runCatching { host.fetchFileList(ip) }.getOrElse {
            host.log("datalink: delete verify — listing failed: ${it.message}"); emptyList()
        }
        host.resumeKeepAlive()
        if (files.isEmpty()) { host.log("datalink: delete verify — no list, cannot confirm"); return null }
        if (files.any { it.recoveredPath }) {
            host.log("datalink: delete verify — recovered paths have no reliable handles; cannot confirm")
            return null
        }
        val survivors = handles.filter { h -> files.any { it.handle == h } }
        return if (survivors.isEmpty()) {
            host.log("datalink: delete verify — handle(s) gone from the list; the delete landed")
            0
        } else {
            host.log("datalink: delete verify — %d handle(s) still listed; NOT re-issuing".format(survivors.size))
            null
        }
    }

    private fun freshSessionDelete(ip: String, payload: ByteArray): Int? {
        if (!host.openAndRegister(ip, subscribe = false)) { host.log("datalink: delete — fresh session open FAILED"); return null }
        host.log("datalink: DELETE 0x00/0x28 (fresh)")
        host.sendDuml(0x00, 0x28, payload, receiverType = 0x01, receiverId = 0)
        val deadline = System.nanoTime() + 3_000_000_000L
        while (System.nanoTime() < deadline) {
            for (d in host.recvAll(200)) host.findRespStatus(d, 0x00, 0x28)?.let {
                host.log("datalink: DELETE reply status=0x%04x".format(it)); return it
            }
            host.sendAck()
        }
        host.log("datalink: DELETE — no reply")
        return null
    }

    /** Per-session request counters — both commands carry one that must advance. See [MediaCommands.deletePayload]. */
    private var delCounter = 1
    private var favCounter = 1

    /**
     * Star / un-star a file (DUML **0x02/0xbf**, decoded from a Mimo capture). Like delete and paging,
     * this is a **write that the live keep-alive session silently drops**, and the pcap shows Mimo only
     * ever favorites with **playback mode active** — so we run it in a fresh registered session that
     * enters playback first, exactly like [MediaListing.freshSessionPage]. Payload: `01 01` · `[handle:u32-LE]` ·
     * `[counter:u32-LE]` · `00` · `[on:u8]` · `00 00 00`, to receiver `0x01`; the handle is the favorite
     * index `0x40100000 + seq*0x40`. Returns true on the camera's `0x00` ack. Blocks (~re-handshake);
     * call on a background thread, serialized so rapid toggles don't overlap sessions.
     */

    fun setFavorite(handle: Long, on: Boolean): Boolean {
        host.refreshSessionForWrite("favourite")
        val payload = MediaCommands.favoritePayload(handle, favCounter++, on)

        // Try INLINE on the live session first (it holds playback + a faithful seq now — #12). No pause,
        // no re-registration. Fall back to a fresh session only if the camera doesn't answer.
        if (host.keepAliveOn) {
            // Same as delete: re-assert playback before the write. Mimo only ever favourites with
            // playback active, and a camera that has drifted out of it answers nothing — which then
            // costs a fresh-session fallback.
            host.runCommand(0x02, 0x0C, SessionFrames.PLAYBACK_ENTER, receiverType = 0x01, receiverId = 0, timeoutMs = 1500)
            host.log("datalink: FAVORITE(inline) 0x02/0xbf handle=0x%08x on=%b".format(handle, on))
            val reply = host.runCommand(0x02, 0xbf, payload, receiverType = 0x01, receiverId = 0)
            val status = reply?.let { MediaCommands.replyStatus(it) }
            host.log("datalink: FAVORITE(inline) status=${status?.let { "0x%04x".format(it) } ?: "no reply"}")
            if (status == 0) return true
        }

        // Fallback: fresh registered session (the pre-#12 path), kept until inline is proven everywhere.
        val ip = host.peerIp ?: return false
        host.dropLiveSession()
        val ok = runCatching { freshSessionFavorite(ip, handle, on) }
            .getOrElse { host.log("datalink: favorite session error: ${it.message}"); false }
        host.resumeKeepAlive()
        return ok
    }

    private fun freshSessionFavorite(ip: String, handle: Long, on: Boolean): Boolean {
        if (!host.openAndRegister(ip, subscribe = false)) { host.log("datalink: favorite — fresh session open FAILED"); return false }
        host.sendDuml(0x02, 0x0c, SessionFrames.PLAYBACK_ENTER, receiverType = 0x01, receiverId = 0)   // enter playback mode
        host.recvAll(200)
        val b = ByteArrayOutputStream()
        b.write(byteArrayOf(0x01, 0x01))
        b.write(le32(handle.toInt()))
        b.write(le32(favCounter++))
        b.write(0x00)
        b.write(if (on) 0x01 else 0x00)
        b.write(byteArrayOf(0x00, 0x00, 0x00))
        host.log("datalink: FAVORITE 0x02/0xbf handle=0x%08x on=%b".format(handle, on))
        host.sendDuml(0x02, 0xbf, b.toByteArray(), receiverType = 0x01, receiverId = 0)
        var status: Int? = null
        val deadline = System.nanoTime() + 2_000_000_000L
        while (status == null && System.nanoTime() < deadline) {
            for (d in host.recvAll(200)) { status = host.findRespStatus(d, 0x02, 0xbf); if (status != null) break }
            if (status == null) host.sendAck()
        }
        // No leave here — see freshSessionHighlights. The keep-alive resumes and keeps holding playback.
        host.log("datalink: FAVORITE reply status=${status?.let { "0x%04x".format(it) } ?: "none"}")
        return status == 0
    }
}
