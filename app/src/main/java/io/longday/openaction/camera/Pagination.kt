package io.longday.openaction.camera

import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.StorageRules

internal object Pagination {
    // Lazy grid pagination — ONE CURSOR PER STORE, because a page request is a PAIR of queries and
    // each one selects a store: counter 1 carries an SD handle, counter 2 an internal handle (the
    // cursor's 0x40000000 bit is the store selector, which is why the newest-page selectors are
    // 0x00000001 and 0x40000001). [seenKeys] dedups across pages, [moreAvailable] = at least one store
    // has an older page.
    //
    // This used to be a single cursor, seeded as the oldest handle at/above 0x40000000 and sent on
    // counter 2, while counter 1 stayed pinned at 0x00000001 forever. So paging walked the INTERNAL
    // store only: SD was re-asked for its newest page every time and the identical answer was deduped
    // away. Two consequences, the second silent —
    //
    //   * on any camera, SD content past the newest page was unreachable;
    //   * on an SD-only body (Action 4, Pocket 3) every handle clears the bit, so the cursor seeded to
    //     0, `moreAvailable` was false however full the card, and the grid simply stopped at 45.
    //
    // The 0x40000000 floor that fitted the old cursor is gone with it. It existed to keep SD handles
    // from derailing a walk through the internal namespace; now each cursor is confined to its own
    // store's slice, so the namespaces cannot mix and nothing needs a hardcoded base. That is also what
    // makes this work on a camera whose handles are 0x0004xxxx — the same code, no per-model constant.
    val SD_STORE = 0
    val INTERNAL_STORE = 1
    /** Newest-page selector per store: the value the camera reads as "start from the top". */
    val NEWEST_SD = 0x00000001L
    val NEWEST_INTERNAL = 0x40000001L

    /**
     * Records requested per file-list query — the `2d` at byte 14 of every `0x00/0x26` we build.
     *
     * Not a number we picked: Mimo's own `BaseFetchData.mCount` is 45, and byte 14 is `0x2d` in all 36
     * list requests across four Mimo captures. Named here so the short-page end-of-list test below is
     * obviously tied to what we actually asked for.
     */
    val PAGE_SIZE = 45

    /**
     * Largest value at manifest offset 0 still treated as this page's record count. A real page never
     * holds more than [PAGE_SIZE] (255 at the widest a `--ei pagesize` debug run asks for); anything
     * bigger is not a count — the field is model-dependent, and several bodies write other data there.
     */
    const val COUNT_MAX = 512

    /**
     * What one store's answer to a page query looked like on the wire, kept by [collectStores] for the
     * page step that follows ([stepPagination]) and for the evidence log.
     *
     * [declared] is the manifest's own `u32-LE` header count — the number of records this page carries
     * (45 on every full page in the fixtures; `0` on an Action 5/6, which writes no count). [records]
     * is how many media-path fields were actually in the bytes. A page with fewer records than it
     * declared was cut short in transit — the collector stopped listening before the last chunks
     * landed — and its tail is missing, which on a list ordered newest-first is the oldest files.
     *
     * [endMarker] is the `0c 01` TLV that sits immediately before the last record's `0d` name field in
     * every captured final page (xtra_13, oa4_6, oa6_*, op3_*) and in none of the full 45-record ones
     * (nano_45, oa4_45, op4_45) — Mimo's `isPageLastFile`. It is the camera saying "nothing older".
     */
    internal class SliceInfo(
        val declared: Int, val records: Int, val endMarker: Boolean, val ended: Boolean,
        /**
         * Data came without a final chunk, an end marker or a declared count that it reaches. An Action 6
         * declares no count, so its short page is the last one only when it also says so.
         */
        val cut: Boolean = false,
    ) {
        /**
         * Fewer records than the header promised: the answer was truncated, not short.
         *
         * [declared] is only trusted when it is a plausible per-page count. Not every model writes the
         * count at offset 0 — several fixtures (`oa4_6`, `nano_delete`, `op3_29`) and the live Xtra carry
         * a large non-count value there (`0x1310…`), which would otherwise read as "declared 300 million,
         * 41 arrived → truncated" on every page. A real page count never exceeds the records we asked for.
         */
        val incomplete: Boolean get() = declared in 1..COUNT_MAX && records < declared
    }

    /**
     * Is there an older page to fetch? Needs a usable cursor **and** a page that came back full.
     *
     * A short page is the end of the library: we asked for [PAGE_SIZE] records and the camera gave us
     * fewer, so it had no more. This used to be the cursor test alone, which is true for any camera
     * holding at least one video — so the pull-up spinner armed on libraries that were already
     * complete, and a pull spent a whole page fetch to append nothing.
     *
     * Mimo answers the same question from a per-record `isPageLastFile` flag. That flag **is** in the
     * manifest: the `0c 01` TLV before the last record's name field, present in every captured final
     * page and absent from every full one ([hasEndMarker]). [storeHasOlderPage] layers it, and the
     * truncation check, on top of this count rule; this stays as the fallback for a decode with no
     * per-store wire facts.
     */
    internal fun hasOlderPage(pageSize: Int, sliceSize: Int, cursor: Long): Boolean =
        cursor > 0L && sliceSize >= pageSize

    /**
     * Does [store]'s slice of a page leave an older page to fetch? Needs the cursor to have moved, and then:
     *
     *  - the camera's `0c 01` end marker ([SliceInfo.endMarker]) is final — nothing older, even on a
     *    page that happens to be full;
     *  - a slice with fewer records than its header declared ([SliceInfo.incomplete]) was **cut short**,
     *    not short: whatever it lost is older than the cursor we just advanced to, so the next page
     *    brings it back. Calling that "end" is exactly how an Xtra lost its three oldest files;
     *  - otherwise the count rule of [hasOlderPage]: a full page means more, a short one means done.
     *
     * [info] null (a merged, no-counter-echo decode) falls back to the count rule alone.
     */
    internal fun storeHasOlderPage(pageSize: Int, sliceSize: Int, cursorMoved: Boolean, info: SliceInfo?): Boolean = when {
        !cursorMoved -> false
        info == null -> sliceSize >= pageSize
        // Truncation outranks the marker: the marker rides the LAST record's name field, and a page that
        // lost chunks in the middle can carry it while the records before it are missing — seen on an
        // Xtra page declaring 21, delivering 17, marker present, 0003–0006 gone.
        info.incomplete -> true
        // The camera sends the newest first, so the lost files are older than the cursor.
        info.cut -> true
        info.endMarker -> false
        else -> sliceSize >= pageSize
    }

    internal data class PageStep(
        val fresh: List<CameraFile>,
        val sdCursor: Long,
        val internalCursor: Long,
        val moreAvailable: Boolean,
    )

    /**
     * Which store a record pages under.
     *
     * [CameraFile.storageKnown] is the fact — set when the record came back from a store-specific query,
     * which is the normal path. The fallbacks are for the camera that doesn't echo the request counter,
     * where [collectStores] returns one merged list: the handle's store bit answers it (the same rule
     * [StorageRules] uses for the HTTP mount), and only if there is no handle at all does the manifest's
     * own list boundary stand in.
     */
    internal fun storeOf(f: CameraFile): Int =
        if (f.storageKnown) f.storage
        else StorageRules.mountGuess(singleSdStorage = false, handle = f.handle, cmdHandle = f.cmdHandle)
            ?: f.group

    fun storeSlice(page: List<CameraFile>, store: Int) = page.filter { storeOf(it) == store }

    /**
     * The oldest usable handle in [store]'s slice of [page] that is strictly older (smaller) than [below],
     * or null when that store has nothing older left.
     *
     * No namespace floor: the slice is already one store, so every handle in it shares a base by
     * construction — that is the whole reason the old `>= 0x40000000` test is gone. Handle 0 is skipped
     * because it means "no handle" (a record whose scan disagreed with the fit, see [withCmdHandles]),
     * not a very old file, and taking it would park the cursor at the bottom forever.
     */
    fun oldestHandle(page: List<CameraFile>, store: Int, below: Long): Long? =
        storeSlice(page, store).map { it.handle }.filter { it != 0L && it < below }.minOrNull()

    /** Dedup key across pages. Store-qualified because the same filename can exist on BOTH stores. */
    fun pageKey(f: CameraFile) = "${storeOf(f)}:${f.path}"

    /**
     * Pure pagination step for the grid's infinite scroll — **one cursor per store**, advanced
     * independently, because a page request is two queries and each selects a store.
     *
     * Given the current cursors and a freshly-decoded [page]: returns the files not already in [seen]
     * (which it updates, keyed by store + path); each store's next cursor = the oldest handle in that
     * store's slice strictly older than that store's current cursor, or the cursor unchanged when the
     * store is out; and whether another page is likely — new files on this one AND at least one store
     * both advanced and came back full ([hasOlderPage]).
     *
     * A store that runs out simply stops advancing while the other keeps going, and a camera with only
     * one store populated pages on that one. Under the old single cursor an SD-only body could not page
     * at all, and every camera's SD content stopped at the newest page.
     */
    internal fun stepPagination(
        pageSize: Int,
        forceWalk: Boolean,
        sdCursor: Long,
        internalCursor: Long,
        page: List<CameraFile>,
        seen: MutableSet<String>,
        info: Map<Int, SliceInfo> = emptyMap(),
    ): PageStep {
        val fresh = page.filter { seen.add(pageKey(it)) }
        val sdOldest = oldestHandle(page, SD_STORE, below = sdCursor)
        val intOldest = oldestHandle(page, INTERNAL_STORE, below = internalCursor)
        var more = fresh.isNotEmpty() && (
            storeHasOlderPage(pageSize, storeSlice(page, SD_STORE).size, sdOldest != null, info[SD_STORE]) ||
                storeHasOlderPage(pageSize, storeSlice(page, INTERNAL_STORE).size, intOldest != null, info[INTERNAL_STORE]))
        // DEBUG `--ez pageforce true`: ignore the short-page test and keep walking while a cursor moves
        // and the page brought something new — to see whether a "final" page really was final.
        if (forceWalk) more = fresh.isNotEmpty() && (sdOldest != null || intOldest != null)
        return PageStep(fresh, sdOldest ?: sdCursor, intOldest ?: internalCursor, more)
    }
}
