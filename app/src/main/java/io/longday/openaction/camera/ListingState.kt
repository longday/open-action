package io.longday.openaction.camera

import io.longday.openaction.core.CameraFile
import io.longday.openaction.net.DumlTransport.Companion.u32le

internal class ListingState(
    private val log: (String) -> Unit,
    private val decoder: ManifestDecoder,
    val pageSize: () -> Int,
    private val forceWalk: () -> Boolean,
    private val debugSizeSet: () -> Boolean = { false },
) {
    val lastSlices = HashMap<Int, Pagination.SliceInfo>()

    // What each store's query last came to ([ListWire.answerState] over the page's own frames), and the stores
    // that have nothing older to give: past their end marker, or given up on. See [unansweredStores].
    private val lastAnswers = HashMap<Int, Answer>()
    val storeEnded = HashSet<Int>()
    var unansweredPages = 0

    /** Files are known to be missing from the list, and no older page will bring them. */
    var gap = false

    var sdCursor = Pagination.NEWEST_SD
        private set
    var internalCursor = Pagination.NEWEST_INTERNAL
        private set
    private val seenKeys = HashSet<String>()

    /**
     * Stores that still hold older files and answered this page with nothing: no records, and neither
     * a start frame (a store with nothing on it) nor a finished list. The camera raised state frames
     * and never sent the data, or said nothing. That is "ask again", not "the store has run out":
     * taking it for the end is how an Action 6 stopped at 177 of its internal files (issue #53).
     */
    fun unansweredStores(page: List<CameraFile>): List<Int> =
        listOf(Pagination.SD_STORE to (sdCursor != Pagination.NEWEST_SD), Pagination.INTERNAL_STORE to (internalCursor != Pagination.NEWEST_INTERNAL))
            .filter { (store, populated) ->
                populated && store !in storeEnded && Pagination.storeSlice(page, store).isEmpty() &&
                    lastAnswers[store] != Answer.DONE && lastAnswers[store] != Answer.EMPTY
            }.map { it.first }

    /** Latch the stores this page showed to be finished: answered, and nothing older behind it. */
    fun noteEndedStores(page: List<CameraFile>, sdMoved: Boolean, internalMoved: Boolean) {
        for ((store, moved) in listOf(Pagination.SD_STORE to sdMoved, Pagination.INTERNAL_STORE to internalMoved)) {
            val slice = Pagination.storeSlice(page, store)
            if (slice.isNotEmpty() && !Pagination.storeHasOlderPage(pageSize(), slice.size, moved, lastSlices[store])) storeEnded += store
        }
    }

    /** Does [store] get a patient transfer on an older page? Only while it has older files to give. */
    fun holds(store: Int) =
        store !in storeEnded && (if (store == Pagination.SD_STORE) sdCursor != Pagination.NEWEST_SD else internalCursor != Pagination.NEWEST_INTERNAL)

    fun storeName(store: Int) = if (store == Pagination.SD_STORE) "SD" else "internal"

    /**
     * Step pagination over a collected [page]: advance the cursors, latch the stores it finished, set
     * `moreAvailable` via [publish] and return the new files. [retry] keeps the pull-up armed for a store that has
     * yet to answer, whatever the stores that did answer say.
     */
    inline fun takePage(
        page: List<CameraFile>, what: String, retry: Boolean = false, publish: (Boolean) -> Unit,
    ): List<CameraFile> {
        val before = sdCursor to internalCursor
        val step = Pagination.stepPagination(pageSize(), forceWalk(), sdCursor, internalCursor, page, seenKeys, lastSlices)
        noteEndedStores(page, step.sdCursor != sdCursor, step.internalCursor != internalCursor)
        // The oldest record is here, so the lost ones are above the cursor.
        if (lastSlices.values.any { it.incomplete && it.endMarker }) gap = true
        sdCursor = step.sdCursor
        internalCursor = step.internalCursor
        val moreAvailable = step.moreAvailable || retry
        publish(moreAvailable)
        log("datalink: $what ${cursorLog()} +${step.fresh.size} new (more=$moreAvailable)" +
            if (retry) " — ${unansweredStores(page).joinToString { storeName(it) }} unanswered, will ask again" else "")
        logPageEvidence(page, step.fresh, before.first, before.second)
        return step.fresh
    }

    /**
     * DEBUG evidence line per store for one page: what the camera declared, what we decoded, whether the
     * end-of-list TLV was there, how the cursor moved, and every record as `seq:handle` in manifest
     * order — enough to reconstruct the walk from a log and to compare the two end-of-list rules
     * (record count vs `0c 01` marker) against what the camera actually had.
     */
    fun logPageEvidence(page: List<CameraFile>, fresh: List<CameraFile>, sdBefore: Long, intBefore: Long) {
        for ((store, name, before, after) in listOf(
            Quad(Pagination.SD_STORE, "SD", sdBefore, sdCursor), Quad(Pagination.INTERNAL_STORE, "internal", intBefore, internalCursor))) {
            val slice = Pagination.storeSlice(page, store)
            val info = lastSlices[store]
            val freshN = fresh.count { Pagination.storeOf(it) == store }
            val handles = slice.map { it.handle }.filter { it != 0L }
            val moved = after != before          // a newest-page selector is replaced, not walked below
            val countRule = Pagination.hasOlderPage(pageSize(), slice.size, if (moved) after else 0L)
            val verdict = Pagination.storeHasOlderPage(pageSize(), slice.size, moved, info)
            log("datalink: page[$name] hdr=${info?.declared ?: "-"} records=${info?.records ?: "-"} decoded=${slice.size}" +
                " end0c01=${info?.endMarker ?: "-"} ended=${info?.ended ?: "-"} incomplete=${info?.incomplete ?: "-"}" +
                " fresh=$freshN cursor 0x%08x→0x%08x".format(before, after) +
                " min=0x%08x last=0x%08x".format(handles.minOrNull() ?: 0L, slice.lastOrNull()?.handle ?: 0L) +
                " | more=$verdict (count-rule alone=$countRule)")
            // The record list is a kilobyte a page — only under a debug page flag, where a walk is
            // being reconstructed; the summary line above is what an ordinary log needs.
            if (slice.isNotEmpty() && (forceWalk() || debugSizeSet())) log("datalink: page[$name] " +
                slice.joinToString(" ") { "%04d:%08x".format(it.seq, it.handle) })
        }
    }
    private data class Quad(val store: Int, val name: String, val before: Long, val after: Long)

    /** Both cursors in hex, for the log — the line that tells you which store is still advancing. */
    private fun cursorLog() = "sd=0x%08x int=0x%08x".format(sdCursor, internalCursor)

    /**
     * Split one collected blob into its per-store answers, so each file's `/v2?storage=` mount is
     * known from the query that returned it instead of guessed from its handle.
     *
     * Both queries are already sent — cursor `0x00000001` under counter 1 and `0x40000001` under
     * counter 2 — and the **cursor's top bit is the store selector**, which the Mimo captures settle:
     * on a Nano `0x00000001` returns the single dock-SD clip and `0x40000001` the 45 internal ones; on
     * an Xtra, 35 SD against 45 internal. Those map straight onto DJI's own `FileLocation`
     * (`SD_CARD=0`, `INTERNAL_STORAGE=1`), which is the same integer the HTTP mount wants. So the two
     * halves only ever needed telling apart, and the response counter does that for free — no extra
     * round trip, no HEAD probe, no handle-bit inference.
     *
     * Falls back to the merged parse (and the old per-file resolution) in the two cases where the
     * split can't be trusted: a camera that doesn't echo the counter, and one that answers both
     * queries with the same list — a single-store body, where there is nothing to attribute.
     */
    fun collectStores(raw: ByteArray, observedPaths: Int = ListWire.distinctPaths(raw)): List<CameraFile> {
        // An empty slice means that store answered with nothing — a camera with no card, or a query
        // that went unanswered. Decoding it anyway logs "no CompositePack records — falling back to
        // flat scrape" and runs a scrape over zero bytes, which reads in the log exactly like a decode
        // failure on a real manifest. Seen on a Nano whose SD query came back empty.
        // The label is only for the log: each store's slice is decoded on its own, so every record in it
        // is group 0 and both stores would otherwise report "list 0" with different bases — which reads
        // like one list being fitted twice rather than two stores each being fitted once.
        val tally = ListWire.chunkTally(raw)
        lastSlices.clear()
        fun sliceOf(ctr: Int): List<CameraFile> {
            val store = if (ctr == ListWire.SD_QUERY_CTR) "SD" else "internal"
            val bytes = ListWire.manifestBytes(raw, requestCtr = ctr)
            val files = bytes.takeIf { it.isNotEmpty() }?.let { decoder.decode(it, store) } ?: emptyList()
            val declared = if (bytes.size >= 4) u32le(bytes, 0).toInt() else -1
            val records = ListWire.countMediaPaths(bytes)
            val endMarker = ListWire.hasEndMarker(bytes)
            val answer = ListWire.answerState(raw, ctr)
            val info = Pagination.SliceInfo(declared, records, endMarker,
                ended = (tally[ctr]?.get(0x03) ?: 0) > 0,
                cut = answer == Answer.STREAMING && !endMarker && records < pageSize() &&
                    !(declared in 1..Pagination.COUNT_MAX && records >= declared))
            lastSlices[if (ctr == ListWire.SD_QUERY_CTR) Pagination.SD_STORE else Pagination.INTERNAL_STORE] = info
            lastAnswers[if (ctr == ListWire.SD_QUERY_CTR) Pagination.SD_STORE else Pagination.INTERNAL_STORE] = answer
            if (info.incomplete) log("datalink: $store slice TRUNCATED — header declares ${info.declared}" +
                " records, ${info.records} arrived (end frame ${if (info.ended) "seen" else "missing"})")
            if (info.cut) log("datalink: $store slice CUT after $records records — no final chunk")
            return files
        }
        val sd = sliceOf(ListWire.SD_QUERY_CTR)
        val internal = sliceOf(ListWire.INTERNAL_QUERY_CTR)
        // A store that answers with nothing and a store that was never answered look identical once the
        // slice is empty, and they need opposite fixes: an unreadable card vs a query the camera dropped.
        // The census separates them by counting the reply frames the camera actually sent under each
        // request counter. Measured on a Nano whose card was unreachable:
        //
        //     ctr1={start=1}  ctr2={data=17,end=12}
        //
        // i.e. the camera OPENED the SD transfer and then streamed no data and no end frame — it answered
        // "nothing there". A missing ctr1 entirely would mean the query never got served, which is ours
        // to fix; `start` with no `data` is the camera's answer and is not a bug.
        if (sd.isEmpty()) log("datalink: SD slice empty — reply frames by request counter: ${ListWire.chunkCensus(raw)}" +
            "; SD control frames: ${ListWire.controlFrames(raw, ListWire.SD_QUERY_CTR)}")
        val ambiguous = sd.isNotEmpty() && internal.isNotEmpty() &&
            sd.map { it.path }.toSet() == internal.map { it.path }.toSet()
        if ((sd.isEmpty() && internal.isEmpty()) || ambiguous) {
            val merged = decoder.decode(ListWire.manifestBytes(raw))
            log("datalink: store split unavailable (${if (ambiguous) "both queries same list" else "no counter echo"})" +
                " — ${merged.size} files, storage resolved per file")
            return merged
        }
        // Internal first on overlap. A valid end frame does not guarantee that every chunk
        // echoed the expected counter. Action 6 also leaves the declared count at zero.
        val split = (internal.map { it.copy(storage = 1, storageKnown = true) } +
            sd.map { it.copy(storage = 0, storageKnown = true) }).distinctBy { it.path }
        if (split.size < observedPaths) {
            log("datalink: store split kept ${split.size} of $observedPaths paths: ${ListWire.chunkCensus(raw)}")
            val merged = decoder.decode(ListWire.manifestBytes(raw))
            val known = split.mapTo(HashSet()) { it.path }
            val missing = merged.filterNot { it.path in known }
            if (missing.isNotEmpty()) {
                // Only trust paths for unattributed records: a broken frame boundary may have
                // borrowed a neighbour's command handle. Resolve their mounts as for no echo.
                return split + missing.map { it.copy(handle = 0, cmdHandle = 0, handleCandidate = 0, recoveredPath = true) }
            }
        }
        log("datalink: per-store lists — SD ${sd.size}, internal ${internal.size} (no probing needed)")
        return split
    }

    fun noStoreAnswered() = lastAnswers.values.all { it == Answer.SILENT || it == Answer.WAITING }

    fun seed(files: List<CameraFile>): Boolean {
        // Seed lazy-pagination state: dedup set + one cursor per store, each the oldest handle in that
        // store's slice of this page. A store with nothing on it keeps its newest-page selector and
        // simply never advances; the other store still pages.
        // One store listed its files, the other never answered: it may have files too.
        gap = lastSlices.values.any { it.records > 0 } && lastAnswers.values.any { it == Answer.SILENT || it == Answer.WAITING }
        seenKeys.clear(); seenKeys.addAll(files.map { Pagination.pageKey(it) })
        val sdOldest = Pagination.oldestHandle(files, Pagination.SD_STORE, below = Long.MAX_VALUE)
        val intOldest = Pagination.oldestHandle(files, Pagination.INTERNAL_STORE, below = Long.MAX_VALUE)
        sdCursor = sdOldest ?: Pagination.NEWEST_SD
        internalCursor = intOldest ?: Pagination.NEWEST_INTERNAL
        var moreAvailable = Pagination.storeHasOlderPage(pageSize(), Pagination.storeSlice(files, Pagination.SD_STORE).size, sdOldest != null, lastSlices[Pagination.SD_STORE]) ||
            Pagination.storeHasOlderPage(pageSize(), Pagination.storeSlice(files, Pagination.INTERNAL_STORE).size, intOldest != null, lastSlices[Pagination.INTERNAL_STORE])
        if (forceWalk()) moreAvailable = sdOldest != null || intOldest != null
        noteEndedStores(files, sdOldest != null, intOldest != null)
        log("datalink: parsed ${files.size} media files (newest page; ${cursorLog()}; more=$moreAvailable)")
        logPageEvidence(files, files, Pagination.NEWEST_SD, Pagination.NEWEST_INTERNAL)
        return moreAvailable
    }
}
