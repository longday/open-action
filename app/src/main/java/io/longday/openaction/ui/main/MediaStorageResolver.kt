package io.longday.openaction.ui.main

import io.longday.openaction.ble.CameraModel
import io.longday.openaction.camera.PathAddressing
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.StorageRules
import io.longday.openaction.net.HttpClient

internal class MediaStorageResolver(private val http: HttpClient, private val model: () -> CameraModel) {
    fun reset() = storageForBit.clear()

    private val storageForBit = HashMap<Int, Int>()   // handle store-bit (0/1) -> resolved /v2 mount (cached)

    /** Stamp each file's HTTP storage index (per-file, by its handle's store bit) and sort newest-first —
     *  shared by the initial fetch and every lazily-loaded older page. See [resolveStorage]. */
    fun applyStorageAndSort(files: List<CameraFile>): List<CameraFile> {
        // Drone media is index-addressed (/v1?file_index=…) — there is no /v2 mount to resolve, and its
        // names carry no `_<14 digits>_` stamp for the camera sort to key on, so order by the manifest's
        // own mtime + index instead. Probing storage here would fire a pointless HEAD per file.
        if (files.any { it.isIndexed }) return files.sortedWith(
            compareByDescending<CameraFile> { it.mtimeEpoch }.thenByDescending { it.fileIndex }
        )
        val out = files.map { f -> f.copy(storage = resolveStorage(f)) }
        return out.sortedWith(compareByDescending<CameraFile> { it.timestamp }.thenByDescending { it.seq })
    }

    /**
     * The `/v2?storage=N` mount for [f], resolved **per file** from its handle's store bit — so even a
     * manifest that fails to split its SD+internal lists into separate groups (the Action 6 has a history
     * of that) still stamps each file's own store correctly, rather than lumping one mount onto both.
     *
     * The handle encodes the physical store: internal sets bit `0x40000000` (Nano `0x4010xxxx`, Xtra/
     * Action 5 internal `0x4004xxxx` → `storage=1`), SD clears it (Xtra SD `0x0004xxxx` → `storage=0`).
     * That's only a **guess** (held 26/26 in the Xtra pcap + on the Nano, but single-store models aren't
     * uniform — Nano/Action 6 serve at storage=1, the Pocket 3 at storage=0), so one HEAD per distinct
     * store confirms it, correcting on a miss. The (bit → mount) result is cached, so a whole manifest
     * costs at most two probes. Photos carry no delete handle → use the group-fitted [CameraFile.cmdHandle];
     * a file with no handle at all (a photos-only list) → direct probe, uncached.
     */
    private fun resolveStorage(f: CameraFile): Int {
        // Pocket 3 (single microSD) is pinned to 0 — no handle math, no probe. See StorageRules.
        if (model().singleSdStorage) return 0
        // The session already knows: this record came back from the store-specific query (cursor
        // 0x00000001 = SD, 0x40000001 = internal), so the mount is a fact, not an inference. Nothing
        // below this line runs for such a file — no handle bit, no HEAD.
        if (f.storageKnown) return f.storage
        // Guess the mount from the record handle's store bit, then confirm with one HEAD (cached per bit).
        val bit = StorageRules.mountGuess(false, f.handle, f.cmdHandle)
            ?: return probeStorage(f)
        return storageForBit.getOrPut(bit) {
            val other = 1 - bit
            when {
                http.headCode(PathAddressing.byPath(bit, f.path)) == 200 -> bit
                http.headCode(PathAddressing.byPath(other, f.path)) == 200 -> other
                else -> bit
            }
        }
    }

    /** Blind mount probe for a file with no handle at all (e.g. a photos-only list, no fittable handle). */
    private fun probeStorage(f: CameraFile): Int {
        for (s in intArrayOf(1, 0)) if (http.headCode(PathAddressing.byPath(s, f.path)) == 200) return s
        return 0
    }
}
