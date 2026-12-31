package io.longday.openaction.camera

import io.longday.openaction.core.CameraFile
import io.longday.openaction.net.DumlTransport.Companion.hex
import io.longday.openaction.net.DumlTransport.Companion.u32le
import java.io.ByteArrayOutputStream
import java.io.IOException

internal class IncompleteListing : IOException("Camera file list incomplete or unanswered")

internal class MediaListing(
    private val host: SessionHost,
    private val decoder: ManifestDecoder,
    private val state: ListingState,
) {
    private companion object {
        // Frame limit for a burst/interval group-expand query (byte 14). Generous — covers long interval
        // timelapses; any spill into older files is filtered out by the group base name. See expandBurstGroup.
        const val GROUP_EXPAND_LIMIT = 120

        /** Consecutive pages a store may go unanswered before its paging is given up on. */
        const val UNANSWERED_PAGE_LIMIT = 2

        /**
         * Deadline for an inline two-store page. A newest-page load on an Xtra takes ~4.5 s; a page on
         * which both stores raise a state frame and take their time is two proceed waits and two streams.
         */
        const val PAGE_STREAM_TIMEOUT_MS = 16_000L
    }

    /** Handshake + register + list. Socket stays open on success. Empty list on failure. */
    fun fetchNewest(ip: String): List<CameraFile> {
        if (!host.openAndRegister(ip, subscribe = true)) return emptyList()
        runCatching { host.syncTime() }   // set the camera clock + timezone to the phone's, on every connect
        host.reportProgress(50)

        // Enter playback BEFORE asking for the list.
        //
        // A Pocket 3 that is still in capture declares the right file count and then serves only part
        // of the records: `6 files (batch 0)` followed by two decoded, both the oldest, after a 4 s
        // wait for data that never came. Once it is in playback the same query returns everything. The
        // official app does it in this order too — playback first, list second.
        //
        // Safe on the bodies that do not need it: entering here is the same call the keep-alive would
        // make a moment later, it is idempotent, and [startKeepAlive] skips it when it already holds.
        // Runs on this thread, which is the session thread and the only one sending right now, so the
        // sequence-interleaving rule that puts this on the keep-alive thread still holds.
        host.enterPlaybackConfirmed()

        val files = queryNewestPage()
        host.moreAvailable = state.seed(files)
        host.reportProgress(100)
        return files
    }

    /**
     * [fetchNewest] on the live session. A new session right after this one costs far more: closing it takes
     * the camera out of playback, and an Action 6 then left the list unanswered for 30 s.
     */
    fun relist(): List<CameraFile>? {
        if (!host.keepAliveOn || host.playbackReported != true) return null
        val blob = host.runManifestQuery(
            ListWire.listCmd(ListWire.SD_QUERY_CTR, Pagination.NEWEST_SD, state.pageSize()),
            ListWire.listCmd(ListWire.INTERNAL_QUERY_CTR, Pagination.NEWEST_INTERNAL, state.pageSize()),
            timeoutMs = PAGE_STREAM_TIMEOUT_MS,
            sdTransfer = ListTransfer.byTick(ListWire.SD_QUERY_CTR, true),
            internalTransfer = ListTransfer.byTick(ListWire.INTERNAL_QUERY_CTR, true)) ?: return null
        val paths = ListWire.distinctPaths(blob)
        val files = state.collectStores(blob, paths)
        if (files.size < paths || (files.isEmpty() && state.noStoreAnswered()) ||
            state.lastSlices.values.any { it.incomplete || it.cut }) return null
        state.storeEnded.clear(); state.unansweredPages = 0
        host.moreAvailable = state.seed(files)
        return files
    }

    /**
     * One `0x00/0x88` presence beat, sent from inside a collect loop.
     *
     * Playback is dropped about a second after it is set unless the app keeps beating, and the
     * keep-alive thread that normally does that ([CameraSession.startKeepAlive]) only takes over once the fetch has
     * returned. A fetch short enough to finish inside the grace period hid this; adding the SD retry
     * pushed it past nine seconds, and the camera fell out of playback and back in — a visible flash on
     * the body, and a window where a store-specific query could be answered from the wrong mode. Each
     * collect batch is a ~700-800 ms receive, so one beat per batch is the documented ~1 Hz cadence.
     */
    private fun holdPlayback() =
        host.sendDuml(0x00, 0x88, SessionFrames.APP_PRESENCE, receiverType = 0x08, receiverId = 1)

    /**
     * The fast initial load: SD query, release of its transfer, internal query, for the newest ~45
     * files of each store. Older pages are lazy — the grid's infinite scroll calls [fetchNextPage].
     */
    private fun queryNewestPage(): List<CameraFile> {
        // Byte-identical to the proven newest-page blob (PaginationTest pins it); built through ListWire.listCmd
        // so a debug page size reaches the first page too.
        host.sendDuml(0x00, 0x26, ListWire.listCmd(ListWire.SD_QUERY_CTR, Pagination.NEWEST_SD, state.pageSize()), receiverType = 0x01, receiverId = 0)
        val blob = ByteArrayOutputStream()
        state.storeEnded.clear(); state.unansweredPages = 0
        var observedPaths = 0
        collectPage(blob, Pagination.NEWEST_INTERNAL, batches = 15, sdHold = true, internalHold = true) { batch, count, changed ->
            holdPlayback()
            observedPaths = maxOf(observedPaths, count)
            if (changed) host.log("datalink: $count files (batch $batch)")
            host.reportProgress((55 + batch * 6).coerceAtMost(95))
        }
        val beforeRetry = blob.size()
        val raw = retrySdIfNotReady(blob)
        if (raw.size > beforeRetry) observedPaths = maxOf(observedPaths, ListWire.distinctPaths(raw))
        val files = state.collectStores(raw, observedPaths)
        if (files.size < observedPaths || (files.isEmpty() && state.noStoreAnswered()) ||
            state.lastSlices.values.any { it.incomplete }) throw IncompleteListing()
        return files
    }

    /**
     * Collect one two-store page into [blob], batch-paced (first load, fresh-session page). The SD
     * query is already out. Its transfer is released once its answer is in, then the internal store is
     * asked with [internalCursor] and its transfer run the same way; the page is over when that one is
     * released. With stores that answer at once: SD release on batch 1, internal query on batch 2,
     * internal release and the end of the page on batch 3, as it always was.
     */
    private fun collectPage(
        blob: ByteArrayOutputStream, internalCursor: Long, batches: Int,
        sdHold: Boolean, internalHold: Boolean, perBatch: (batch: Int, count: Int, changed: Boolean) -> Unit = { _, _, _ -> },
    ) {
        val sd = ListTransfer.byBatch(ListWire.SD_QUERY_CTR, sdHold)
        val internal = ListTransfer.byBatch(ListWire.INTERNAL_QUERY_CTR, internalHold)
        var internalAskedAt = -1
        var internalFrom = 0
        var lastCount = -1
        for (batch in 0 until batches) {
            for (r in host.recvAll(800)) blob.write(r); host.sendAck()
            val raw = blob.toByteArray()
            val count = ListWire.distinctPaths(raw)
            perBatch(batch, count, count != lastCount)
            lastCount = count
            if (!sd.released) stepTransfer(sd, batch, raw)
            else if (internalAskedAt < 0) {
                host.sendDuml(0x00, 0x26, ListWire.listCmd(ListWire.INTERNAL_QUERY_CTR, internalCursor, state.pageSize()), receiverType = 0x01, receiverId = 0)
                internalAskedAt = batch
                internalFrom = raw.size                    // frames before this belong to an earlier transfer
            } else if (stepTransfer(internal, batch - internalAskedAt, raw, internalFrom)) break
        }
    }

    /**
     * One collect step of a list transfer's lifecycle: tell a camera that is waiting to proceed, or
     * release the transfer once [t] says its answer is in. True on the step the release goes out.
     *
     * [from] is where this query's frames start in [raw]: after an earlier answer under the same
     * counter (the SD retry), or after whatever a previous page's transfer was still sending.
     */
    fun stepTransfer(t: ListTransfer, step: Int, raw: ByteArray, from: Int = 0): Boolean {
        val name = if (t.ctr == ListWire.SD_QUERY_CTR) "SD" else "internal"
        val bytes = ListWire.manifestBytes(raw, requestCtr = t.ctr)
        val records = ListWire.countMediaPaths(bytes)
        var answer = ListWire.answerState(raw, t.ctr, from)
        // Where the body writes a count, every declared record being in settles it, flag or no flag.
        if (answer == Answer.STREAMING && bytes.size >= 4 && u32le(bytes, 0) in 1..Pagination.COUNT_MAX.toLong() &&
            records >= u32le(bytes, 0)) answer = Answer.DONE
        when (t.next(step, answer, records)) {
            ListTransfer.Action.PROCEED -> {
                host.log("datalink: $name list raised a state frame before any data — sending proceed (4A 02)")
                host.sendDuml(0x00, 0x26, ListWire.listProceed(t.ctr), receiverType = 0x01, receiverId = 0)
            }
            ListTransfer.Action.RELEASE -> {
                if (answer == Answer.WAITING || answer == Answer.SILENT)
                    host.log("datalink: $name list still ${answer.name.lowercase()} — releasing its transfer unanswered")
                host.sendDuml(0x00, 0x26, ListWire.listRelease(t.ctr), receiverType = 0x01, receiverId = 0)
                return true
            }
            ListTransfer.Action.WAIT -> {}
        }
        return false
    }

    /**
     * Re-ask for the SD list when the first query came back with nothing.
     *
     * A store is not necessarily mounted the moment the camera confirms playback. An Osmo Nano with a
     * card in its dock answers the store-0 query `0x00/0x26` -> `d8` and opens an empty transfer, while
     * answering the store-1 query `00` in the same session a few ms later — so the grid shows internal
     * only and the card looks absent. DJI Mimo never sees `d8` because it lets ~1.7 s pass between the
     * playback confirmation and its first list query; we send ours ~50 ms after it.
     *
     * Rather than delay every load for the one camera that needs it, ask again once the first pass is
     * over — by then several seconds have gone by, which is the whole point. Costs one query, and only
     * on a camera that returned an empty SD slice (which is also the genuine no-card case).
     */
    private fun retrySdIfNotReady(blob: ByteArrayOutputStream): ByteArray {
        val first = blob.toByteArray()
        if (ListWire.manifestBytes(first, requestCtr = ListWire.SD_QUERY_CTR).isNotEmpty()) return first
        host.log("datalink: SD store answered empty — re-asking once (it may not have been mounted yet)")
        host.sendDuml(0x00, 0x26, ListWire.listCmd(ListWire.SD_QUERY_CTR, Pagination.NEWEST_SD, state.pageSize()), receiverType = 0x01, receiverId = 0)
        val sd = ListTransfer.byBatch(ListWire.SD_QUERY_CTR)
        for (batch in 0 until 6) {
            for (r in host.recvAll(700)) blob.write(r); host.sendAck()
            holdPlayback()
            // Judge this query by its own frames: the blob still holds the first, empty answer.
            if (!sd.released) stepTransfer(sd, batch, blob.toByteArray(), from = first.size)
        }
        val again = blob.toByteArray()
        val n = ListWire.countMediaPaths(ListWire.manifestBytes(again, requestCtr = ListWire.SD_QUERY_CTR))
        host.log("datalink: SD retry -> $n record(s)")
        return again
    }

    /**
     * Fetch the next OLDER page for the grid's infinite scroll, returning ONLY the newly-seen files
     * (empty when exhausted). Pagination (from a DJI-Mimo pcap): enter PLAYBACK MODE (0x02/0x0c=01 01 00
     * 01), then per page query(SD cursor) → release of that transfer once it has answered ([ListTransfer])
     * → query(internal cursor), each cursor a 4-byte LE handle at bytes 10-13. The camera drops the
     * datalink after ~2 pages and any keepalive drifts udpSeq out of window, so each call runs in a
     * FRESH registered session (like the delete flow), then restores the browse keep-alive. Blocking;
     * call off the UI thread.
     */
    fun fetchNextPage(): List<CameraFile> {
        if (!host.moreAvailable) return emptyList()

        // Inline on the live session first (playback held) — the win that makes scroll instant (#12).
        // Same frame sequence as the fresh path: query(state.sdCursor) → release of that transfer once its
        // answer is in → query(state.internalCursor). Run Pagination.stepPagination (which advances the cursors) ONLY on
        // a non-empty decode, so a failed inline query falls through to the fresh path without
        // double-advancing.
        if (host.keepAliveOn) {
            // A two-store page can take several seconds: the Xtra answered the internal query ~2.5 s
            // after the SD one on a newest-page load. The old 4 s deadline cut such pages short.
            val blob = host.runManifestQuery(
                ListWire.listCmd(ListWire.SD_QUERY_CTR, state.sdCursor, state.pageSize()),
                ListWire.listCmd(ListWire.INTERNAL_QUERY_CTR, state.internalCursor, state.pageSize()),
                timeoutMs = PAGE_STREAM_TIMEOUT_MS,
                sdTransfer = ListTransfer.byTick(ListWire.SD_QUERY_CTR, state.holds(Pagination.SD_STORE)),
                internalTransfer = ListTransfer.byTick(ListWire.INTERNAL_QUERY_CTR, state.holds(Pagination.INTERNAL_STORE)))
            val page = blob?.let { state.collectStores(it) } ?: emptyList()
            // A truncated slice is not a page: taking it would make the count rule call the library
            // finished. Neither is one where a store that has older files answered with nothing. Re-ask
            // in a fresh session instead, whose 800 ms windows give the camera room to finish.
            val truncated = state.lastSlices.values.any { it.incomplete || it.cut }
            val unanswered = state.unansweredStores(page)
            if (page.isNotEmpty() && !truncated && unanswered.isEmpty()) {
                state.unansweredPages = 0
                return takePage(page, "next page(inline)")
            }
            if (truncated || unanswered.isNotEmpty()) state.logPageEvidence(page, emptyList(), state.sdCursor, state.internalCursor)
            host.log("datalink: next page(inline) ${when {
                truncated -> "TRUNCATED"
                unanswered.isNotEmpty() -> "${unanswered.joinToString { state.storeName(it) }} UNANSWERED"
                else -> "empty"
            }} — fresh-session fallback")
        }

        // Fallback: fresh registered session (pre-#12 path).
        val ip = host.peerIp ?: return emptyList()
        host.dropLiveSession()
        val fresh = runCatching { freshSessionPage(ip) }
            .getOrElse { host.log("datalink: next-page session error: ${it.message}"); emptyList() }
        host.resumeKeepAlive()
        return fresh
    }

    /** One older page in a fresh playback session; advances both cursors + [host.moreAvailable]; returns new files. */
    private fun freshSessionPage(ip: String): List<CameraFile> {
        if (!host.openAndRegister(ip, subscribe = false)) { host.log("datalink: next-page open FAILED"); return emptyList() }
        host.sendDuml(0x02, 0x0c, SessionFrames.PLAYBACK_ENTER, receiverType = 0x01, receiverId = 0)     // enter playback
        for (b in 0 until 2) { host.recvAll(250); host.sendAck() }
        val blob = ByteArrayOutputStream()
        host.sendDuml(0x00, 0x26, ListWire.listCmd(ListWire.SD_QUERY_CTR, state.sdCursor, state.pageSize()), receiverType = 0x01, receiverId = 0)
        collectPage(blob, state.internalCursor, batches = 14, sdHold = state.holds(Pagination.SD_STORE), internalHold = state.holds(Pagination.INTERNAL_STORE))
        val page = state.collectStores(blob.toByteArray())
        // A store that went unanswered keeps the page open for another pull. Twice in a row and it is
        // given up on, so a store that will never answer cannot keep the spinner armed for ever.
        val unanswered = state.unansweredStores(page)
        if (unanswered.isEmpty()) state.unansweredPages = 0
        else if (++state.unansweredPages >= UNANSWERED_PAGE_LIMIT) {
            host.log("datalink: ${unanswered.joinToString { state.storeName(it) }} went unanswered ${state.unansweredPages} pages running — giving up on it")
            state.storeEnded += unanswered; state.unansweredPages = 0
            state.gap = true
        }
        return takePage(page, "next page", retry = state.unansweredStores(page).isNotEmpty())
    }

    private fun takePage(page: List<CameraFile>, what: String, retry: Boolean = false): List<CameraFile> {
        return state.takePage(page, what, retry) { host.moreAvailable = it }
    }

    /**
     * Enumerate a burst/interval group's frames WITHOUT probing — the group-expand `0x00/0x26` query the
     * official app uses (RE'd from a Mimo pcap). The grid manifest lists only the group lead (`…_001`);
     * re-querying with the GROUP HANDLE returns a small manifest of every frame with its real path, thumb
     * and size. Handle = `0x40100000 + seq*0x40` (the favorite-handle formula). Runs in a fresh playback
     * session (the live keep-alive would drop the write), like [fetchNextPage]. Blocking; call off-UI.
     * Returns the frames in sub-index order, or just [lead] if it isn't a group / the query came back empty.
     */
    fun expandBurstGroup(lead: CameraFile): List<CameraFile> {
        val base = lead.groupKey ?: return listOf(lead)
        val ip = host.peerIp ?: return listOf(lead)
        // Handle namespace differs per camera AND per store, so use the manifest-fitted handle (see
        // withCmdHandles) — a hardcoded Nano formula returned 0 frames on the Xtra.
        val handle = lead.cmdHandle.takeIf { it != 0L } ?: return listOf(lead)

        // Inline on the live session first (playback held): query + trigger, collect the stream (#12).
        if (host.keepAliveOn) {
            val blob = host.runManifestQuery(ListWire.groupCmd(1, handle, GROUP_EXPAND_LIMIT), hex("4a040e1001000000000001000000"))
            if (blob != null) {
                val all = decoder.decode(ListWire.manifestBytes(blob))
                val group = all.filter { it.name.startsWith(base) }.sortedBy { it.subIndex }
                host.log("datalink: group-expand(inline) $base → ${group.size} frames (of ${all.size})")
                if (group.size > 1) return group
            }
        }

        // Fallback: fresh registered session (pre-#12 path).
        host.dropLiveSession()
        val frames = runCatching { freshSessionExpand(ip, handle, base) }
            .getOrElse { host.log("datalink: group-expand error: ${it.message}"); emptyList() }
        host.resumeKeepAlive()
        return frames.takeIf { it.size > 1 } ?: listOf(lead)
    }

    /** One group-expand in a fresh playback session; returns the frames whose name shares [base] (the
     *  query can spill into older files, so filter to the group), oldest-first by sub-index. */
    private fun freshSessionExpand(ip: String, handle: Long, base: String): List<CameraFile> {
        if (!host.openAndRegister(ip, subscribe = false)) { host.log("datalink: group-expand open FAILED"); return emptyList() }
        host.sendDuml(0x02, 0x0c, SessionFrames.PLAYBACK_ENTER, receiverType = 0x01, receiverId = 0)     // enter playback
        for (b in 0 until 2) { host.recvAll(250); host.sendAck() }
        val blob = ByteArrayOutputStream()
        host.sendDuml(0x00, 0x26, ListWire.groupCmd(1, handle, GROUP_EXPAND_LIMIT), receiverType = 0x01, receiverId = 0)
        var lastCount = -1; var stable = 0
        for (batch in 0 until 10) {
            for (r in host.recvAll(700)) blob.write(r); host.sendAck()
            if (batch == 1) host.sendDuml(0x00, 0x26, hex("4a040e1001000000000001000000"), receiverType = 0x01, receiverId = 0)
            val c = ListWire.distinctPaths(blob.toByteArray())
            if (batch >= 3 && c > 0 && c == lastCount) { if (++stable >= 2) break } else stable = 0
            lastCount = c
        }
        val all = decoder.decode(ListWire.manifestBytes(blob.toByteArray()))
        val group = all.filter { it.name.startsWith(base) }.sortedBy { it.subIndex }
        host.log("datalink: group-expand $base → ${group.size} frames (of ${all.size} returned)")
        return group
    }
}
