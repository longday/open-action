package io.longday.openaction.camera

import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.FileLog
import io.longday.openaction.core.ManifestHex
import io.longday.openaction.net.DumlTransport.Companion.u32le

internal class ManifestDecoder(private val log: (String) -> Unit) {
    private val reader = RecordReader(log)
    private val flat = FlatManifestScrape(log)

    /**
     * Remaining hex-dump budget for this session, in bytes of manifest.
     *
     * The raw file-list blob is dumped for **every** camera, verified or not: a failed decode has
     * always dumped, which is useless for the case that actually matters — a new camera whose
     * manifest decodes *fine* but whose bytes we have never seen. A Pocket 4 Pro listed 46 files
     * perfectly and left us with no fixture, because success was silent.
     *
     * The budget is the only thing keeping that affordable. A 45-record manifest is ~37 KB, which is
     * ~1200 log lines: fine once as a diagnostic, ruinous on every page of an infinite scroll. Two
     * pages' worth is enough to reconstruct a fixture and see how paging changes the blob; past that
     * the log stops being something a tester can send. Lines only reach a file when "Save logs" is
     * on, so an ordinary run pays nothing but logcat.
     */
    var dumpBudgetBytes = 80_000
        private set

    /** Ceiling on a single dump, budgeted or not — the head carries the layout, the tail is noise. */
    private val DUMP_MAX_BYTES = 64_000

    /**
     * Decode the reassembled manifest. [decodeComposite] structurally handles every CompositePack
     * layout on the Osmo line (Nano, Xtra, Action 5/6, Pocket 3 — photos and videos, stock or
     * custom-prefixed). Only a blob with *no* CompositePack media-path field at all — a genuinely
     * different list format — reaches [FlatManifestScrape.parseFlat]'s loose scrape, and we dump the bytes so that
     * unknown layout can be cracked (paths/filenames only — no credentials or coordinates).
     */

    fun decode(bytes: ByteArray, store: String = ""): List<CameraFile> {
        val comp = decodeComposite(bytes, store)
        if (comp.isNotEmpty()) {
            log("datalink: decoded ${comp.size} CompositePack records${storeTag(store)} " +
                "(${comp.count { it.resLabel != null }} fps, ${comp.count { it.proxyPath != null }} proxies, " +
                "${comp.count { it.starred }} starred, " +
                "${comp.count { it.deletable }} deletable, ${comp.count { it.sizeBytes > 0 }} sized)")
            dumpManifest(bytes)
            return flagHandleCollisions(comp)
        }
        log("datalink: no CompositePack records — dumping manifest, falling back to flat scrape")
        // Unbudgeted: a decode failure is rare, and it is the one case where the bytes are the
        // whole report. Losing them to a budget would defeat the point.
        dumpManifest(bytes, budgeted = false)
        return flat.parseFlat(bytes)
    }

    /**
     * Shout if two files claim the same delete handle.
     *
     * `0x00/0x28` addresses a file by handle, not by path, so a duplicated handle does not fail — it
     * deletes the *other* file and the grid then drops the cell that was asked for, which reads as
     * success. That is precisely what a photo inheriting the next video's handle used to do, so this is
     * the one invariant worth asserting at runtime rather than only in a test.
     *
     * Silent when healthy. Small lists are dumped in full: on a controlled 4-file card the handles are
     * the whole point, and the volume is trivial.
     */
    private fun flagHandleCollisions(files: List<CameraFile>): List<CameraFile> {
        val dupes = files.filter { it.handle != 0L }.groupBy { it.handle }.filter { it.value.size > 1 }
        for ((h, group) in dupes) {
            log("datalink: ⚠ HANDLE COLLISION 0x%08x shared by %s — delete disabled for these"
                .format(h, group.joinToString { it.name }))
        }
        if (files.size <= 12) {
            for (f in files) log("datalink:   %-44s handle=0x%08x".format(f.name.take(44), f.handle))
        }
        if (dupes.isEmpty()) return files
        val shared = dupes.keys
        return files.map { if (it.handle in shared) it.copy(handleShared = true) else it }
    }

    /**
     * Structural decoder for DJI's **CompositePack** media manifest (the record format the delete path
     * `0x00/0x28` already trusts). Every field is length-delimited, so it's read tag → length → value
     * — never grepped, and never validated against a filename pattern. That's the whole point: the
     * decoder doesn't know or care what a DJI filename looks like, so custom Folder/File name prefixes
     * (the camera's *Naming Management* feature — `_A01`, `_DOA5`, `_OP3`) and any future convention
     * decode identically to stock, because the path and name arrive as raw length-delimited strings.
     *
     * Anchor: the **media-path field** — the most self-identifying thing in a record:
     * ```
     *   1a [total:u8] 00 00 00 01  <ascii "DCIM/…", total-6 bytes>     media path (this record)
     *   1a [total:u8] 00 00 00 02  <ascii "MISC/…">                    thumbnail path
     *   0d [len:u8]                <ascii "<name>.<ext>">              filename — read only for its ext
     * ```
     * The delete **handle** (`u32-LE @ head`) and video **byte size** (`u32-LE @ head+38`) hang off a
     * marker `03 ff 19 06` at `head+8` present on **video records only**; it's read opportunistically
     * (photos → handle 0 / size 0). Reproduces all 45 Nano and 13 Xtra files, photos included, and the
     * Pocket 3 / OA5 / OA6 lists. Empty when no media-path field is present → [decodeManifest] scrapes.
     */
    internal fun decodeComposite(bytes: ByteArray, store: String = ""): List<CameraFile> {
        // Locate every media-path field (one per record). Read by length; the 6-byte `1a … 00 00 00 01`
        // signature plus the `DCIM/` prefix makes a false hit in binary essentially impossible.
        data class Media(val pos: Int, val end: Int, val path: String)
        val medias = ArrayList<Media>()
        var i = 0
        while (i < bytes.size) {
            val f = ListWire.readPathField(bytes, i, sub = 1, prefix = "DCIM/")
            if (f != null) { medias.add(Media(i, f.end, f.value)); i = f.end } else i++
        }
        if (medias.isEmpty()) return emptyList()

        val boundary = listBoundary(bytes, medias.size)
        if (boundary > 0) log("datalink: 2 manifest lists ($boundary + ${medias.size - boundary} records)")

        val byPath = LinkedHashMap<String, CameraFile>() // dedup by media path (the list can page-repeat)
        for (k in medias.indices) {
            val m = medias[k]
            val lo = if (k > 0) medias[k - 1].end else 0
            val hi = if (k + 1 < medias.size) medias[k + 1].pos else bytes.size
            val group = if (boundary > 0 && k >= boundary) 1 else 0
            byPath.putIfAbsent(m.path, reader.resolveRecord(bytes, m.path, lo, hi, m.pos).copy(group = group))
        }
        return withCmdHandles(byPath.values.toList(), store)
    }

    /** " [internal]" when the caller knows which store these bytes came from; "" when it doesn't. */
    private fun storeTag(store: String) = if (store.isEmpty()) "" else " [$store]"

    /**
     * How a handle fit names the list it fitted.
     *
     * A store-specific query's answer is decoded on its own, so every record in it is group 0 — two
     * stores would both report "list 0" with different bases, reading like one list fitted twice. When
     * the caller knows the store, say so; the merged decode (no counter echo) still has real groups and
     * keeps naming them.
     */
    private fun fitLabel(store: String, group: Int) = when {
        store.isEmpty() -> "list $group"
        group == 0 -> store
        else -> "$store list $group"
    }

    /**
     * Fill [CameraFile.cmdHandle] by fitting `handle = base + seq*step` **per storage list** to the video
     * records that expose a handle, then applying it to every record in that list (photos included, which
     * is the point — they carry no handle of their own but favorite/group-expand need one).
     *
     * Data-driven on purpose: the namespace differs per camera *and* per store — Nano `0x40100000` step
     * `0x40`, Xtra SD `0x00040000` step `0x10`, Xtra internal `0x40040000` — so hardcoding one formula
     * silently produced garbage handles on the Xtra (group-expand returned 0 frames, photo favorite
     * failed). [step] is the most common positive delta over seq-adjacent pairs and [base] the most common
     * `handle - seq*step`, so a stray record can't skew the fit; an unfittable list just leaves 0.
     */
    private fun withCmdHandles(files: List<CameraFile>, store: String = ""): List<CameraFile> {
        val fits = HashMap<Int, Pair<Long, Long>>()          // storage list -> (base, step)
        for ((group, list) in files.groupBy { it.group }) {
            val pts = list.filter { it.handle != 0L && it.seq > 0 }
                .map { it.seq to it.handle }.distinctBy { it.first }.sortedBy { it.first }
            if (pts.size < 2) continue
            val steps = pts.zipWithNext()
                .mapNotNull { (a, b) -> ((b.second - a.second) / (b.first - a.first)).takeIf { it > 0 } }
            val step = steps.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: continue
            val base = pts.map { it.second - it.first * step }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: continue
            fits[group] = base to step
            log("datalink: handle fit (${fitLabel(store, group)}): " +
                "base=0x${base.toString(16)} step=0x${step.toString(16)}")
        }
        if (fits.isEmpty()) return files
        var promoted = 0
        var revoked = 0
        val out = files.map { f ->
            val fit = fits[f.group]
            if (fit == null || f.seq <= 0) return@map f
            val fitted = fit.first + f.seq * fit.second
            when {
                // Two independent sources agree: the bytes at the record's fixed marker position, and
                // a formula fitted to the handles OTHER records exposed. That is the bar for a
                // command that destroys a file — and it is how a Pocket 3's stills become deletable
                // without inventing anything, since their handle was always in the record and only the
                // guard-byte scan refused to read it.
                f.handle == 0L && f.handleCandidate != 0L && f.handleCandidate == fitted -> {
                    promoted++
                    f.copy(handle = f.handleCandidate, cmdHandle = fitted)
                }
                // The scan produced a handle the fit contradicts. Something is being read out of the
                // wrong place — a record boundary overrun did exactly this once, handing a photo the
                // neighbouring video's handle — and there is no way to tell which of the two is right.
                // Drop it: the file loses delete, which is recoverable, rather than deleting whatever
                // else lives at that handle, which is not.
                f.handle != 0L && f.handle != fitted -> {
                    revoked++
                    f.copy(handle = 0L, cmdHandle = fitted)
                }
                else -> f.copy(cmdHandle = fitted)
            }
        }
        if (promoted > 0) log("datalink: $promoted record(s) took their handle from the fixed marker (fit agrees)")
        if (revoked > 0) log("datalink: $revoked handle(s) disagreed with the fit — not deletable")
        return out
    }

    /**
     * Index of the first record of the *second* per-storage list, or -1 if the manifest holds one list.
     *
     * With a card in, the camera concatenates two lists — **SD first, then internal** — each opening
     * with its own `[u32-LE count][u32-LE size][u32-LE ts]…` header. Proven by dumping the same camera
     * with and without a card: the no-card manifest is byte-identical to the mixed manifest's *second*
     * list. So the leading count covers only the first list, and the rest belong to the second.
     *
     * The record handles corroborate it (SD `0x0004xxxx` vs internal `0x4004xxxx`), but the handle
     * namespace isn't confirmed across models — and photos carry no handle at all — so the split comes
     * from the count, which every model writes.
     */
    private fun listBoundary(bytes: ByteArray, records: Int): Int {
        if (bytes.size < 4) return -1
        val declared = u32le(bytes, 0).toInt()
        return if (declared in 1 until records) declared else -1
    }

    /**
     * Dump the reassembled manifest as hex when a model's layout doesn't decode, so a single test run
     * gives us the actual bytes to reverse. Emitted in fixed-width rows with the byte offset, the way
     * we hand-decoded the Nano/Xtra records — enough to see the count header and where the filename /
     * extension / handle fields sit. Contents are paths and filenames only; the passphrase and GPS
     * never travel on this datalink, so this is safe for the shared "Save logs" file.
     */
    internal fun dumpManifest(bytes: ByteArray, budgeted: Boolean = true) {
        // File-only. The dump exists to turn a *saved* log into a fixture; sending it to logcat as
        // well actively destroys the thing it was meant to help with. Measured on a Nano browse: the
        // 256 KiB ring buffer ended up 61% hex with only 39 of our lines left in it, and the whole
        // session — connect, storage pushes, the manifest summary — had already been evicted by the
        // time anyone went looking. Logging off means no dump, which is also the right default.
        if (!FileLog.isOn()) return
        if (budgeted) {
            if (dumpBudgetBytes <= 0) return
            if (bytes.size > dumpBudgetBytes) {
                log("datalink: manifest hex suppressed (${bytes.size}B, budget ${dumpBudgetBytes}B left) " +
                    "— earlier pages in this log already carry the layout")
                dumpBudgetBytes = 0
                return
            }
            dumpBudgetBytes -= bytes.size
        }
        // Hard cap even on the unbudgeted failure path. "A decode failure is rare, so dump it all"
        // was wrong: when reassembly finds no chunks, manifestBytes hands back the whole RAW blob —
        // every datagram the collect loop hoovered up, telemetry included. A Pocket 3 log did this
        // twice in 90 s, 541 KB and 878 KB, and 21000 of that log's 44578 lines were the two dumps.
        // The head is where the layout lives; past that it is a transcript of the camera talking to
        // itself, and a log too big to send is a log we do not get.
        val shown = minOf(bytes.size, DUMP_MAX_BYTES)
        // The declared size must be what is actually dumped: tools/hexdump_to_bin.py verifies the
        // recovered length against it and drops the block on a mismatch. Total goes after it.
        ManifestHex.dump({ log(it) }, bytes, shown)
    }
}
