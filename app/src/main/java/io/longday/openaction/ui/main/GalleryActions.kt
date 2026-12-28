package io.longday.openaction.ui.main

import androidx.appcompat.app.AlertDialog
import io.longday.openaction.R
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.MediaSession
import io.longday.openaction.nas.NasJob

internal class GalleryActions(
    private val host: MainHost,
    private val session: CameraSessionInfo,
    private val queue: GalleryQueue,
    private val setStarred: (String, Boolean) -> Unit,
    private val removeFromGrid: (Set<String>) -> Unit,
    private val transfer: TransferGate,
    private val receive: (CameraFile) -> Unit,
) {
    // EVERY camera write goes through this one worker. They can each fall back to tearing the keep-alive
    // down and re-handshaking, so two running at once fight over the socket. Observed on an Xtra Edge Pro:
    // four deletes tapped in ~15 s ran on four threads, the first one's verify re-list re-opened the
    // session underneath the other three, and the result was `handshake FAILED`, a 51-byte garbage
    // manifest, a grid emptied to 0 files and a dead session — from four deletes the camera had accepted.
    // Serialized, they queue behind each other instead.
    private val cmdExec = java.util.concurrent.Executors.newSingleThreadExecutor()

    /**
     * Long-press a cell → an actions dialog: **Favorite/Unfavorite** (DUML 0x02/0xbf) and, when the file
     * has a delete handle, **Delete** (0x00/0x28). Both are camera writes run off the UI thread. An Action 6
     * original can also be received over a shared Wi-Fi network. Keeping
     * these on the grid (not the preview) means the preview never touches the datalink.
     */
    fun onGridLongPress(f: CameraFile) {
        val dl = session.datalink() ?: run { logLine("Long-press: no live datalink session."); host.toast(host.activity.getString(R.string.not_connected)); return }
        val fav = host.activity.getString(if (f.starred) R.string.unfavorite else R.string.favorite)
        val del = host.activity.getString(R.string.delete)
        val nas = host.activity.getString(R.string.nas_action)
        val actions = buildList {
            add(fav)
            if (session.modelId == 0x0018 && NasJob.supports(f) && !transfer.running) add(nas)
            if (f.deletable) add(del)
        }.toTypedArray()
        AlertDialog.Builder(host.activity)
            .setTitle(f.name)
            .setItems(actions) { _, which ->
                when (actions[which]) {
                    del -> confirmDelete(f, dl)
                    nas -> receive(f)
                    else -> toggleFavorite(f, dl)
                }
            }
            .show()
    }

    /** Toggle the camera's ⭐ favorite for [f] (DUML 0x02/0xbf). Optimistic grid badge; the write runs on
     *  the serialized favorite worker and reverts the badge on failure. */
    private fun toggleFavorite(f: CameraFile, dl: MediaSession) {
        val on = !f.starred
        // A drone addresses by file_index; a path camera by its manifest handle, or the manifest-fitted
        // one for photos (a hardcoded Nano formula is why photo favorites failed on the Xtra — see
        // withCmdHandles). opHandle covers handle and file_index; cmdHandle is the photo fallback.
        val favHandle = if (f.opHandle != 0L) f.opHandle else f.cmdHandle
        if (favHandle == 0L) { host.toast(host.activity.getString(R.string.favorite_no_handle, f.name)); return }
        // Optimistic badge only — the camera's manifest is the single source of truth for star state, so a
        // reload shows whatever the camera reports (the Xtra reports none; that's fine, we don't fake it).
        setStarred(f.path, on)
        host.toast(host.activity.getString(if (on) R.string.favoriting else R.string.unfavoriting, f.name))
        cmdExec.execute {
            val ok = runCatching { dl.setFavorite(favHandle, on) }.getOrDefault(false)
            if (!ok) host.main.post { setStarred(f.path, !on); host.toast(host.activity.getString(R.string.favorite_failed)) }
        }
    }

    /** Confirm + delete [f] from the camera (DUML 0x00/0x28) — irreversible, so it's gated by a dialog. */
    private fun confirmDelete(f: CameraFile, dl: MediaSession) {
        val hx = "0x%08x".format(f.opHandle)
        AlertDialog.Builder(host.activity)
            .setTitle(R.string.delete_from_camera_title)
            .setMessage(host.activity.getString(R.string.delete_from_camera_message, f.name, hx))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                logLine("DELETE requested: ${f.name} (handle $hx)")
                host.toast(host.activity.getString(R.string.deleting, f.name))
                cmdExec.execute {
                    val status = runCatching { dl.deleteFiles(listOf(f.opHandle)) }.getOrNull()
                    host.main.post {
                        when (status) {
                            0 -> {
                                logLine("DELETE OK (status 0x0000): ${f.name}")
                                host.toast(host.activity.getString(R.string.deleted, f.name))
                                removeFromGrid(setOf(f.path))
                            }
                            null -> { logLine("DELETE: no response (timeout / no session)."); host.toast(host.activity.getString(R.string.delete_no_response)) }
                            else -> {
                                logLine("DELETE failed: status 0x%04x for %s".format(status, f.name))
                                host.toast(host.activity.getString(R.string.delete_failed, status))
                            }
                        }
                    }
                }
            }
            .show()
    }

    /**
     * Confirm + delete everything ticked in Select mode.
     *
     * One `0x00/0x28` carries the whole selection — the official app deleting eleven files sends a
     * single command with eleven handles and gets one `0000` back, so this is not a loop over
     * [confirmDelete] and must not become one: eleven round trips would each pay the write-window
     * re-registration, and a partial failure halfway through leaves no way to say what went.
     *
     * Files the manifest gave no usable handle for are dropped from the batch rather than guessed at
     * — [CameraFile.deletable] already covers both a missing handle (a Pocket 3 still) and one shared
     * with another file, which for an irreversible command must disqualify every claimant.
     */
    fun onBulkDeleteClicked() {
        val dl = session.datalink() ?: return
        val picked = queue.selectedEntries().map { it.first }
        if (picked.isEmpty()) return
        val (deletable, skipped) = picked.partition { it.deletable }
        if (deletable.isEmpty()) { host.toast(host.activity.getString(R.string.bulk_delete_none)); return }

        // Name the first few rather than all of them: the count is in the title, and a dialog listing
        // forty filenames scrolls the buttons off screen.
        val shown = deletable.take(BULK_DELETE_NAMES_SHOWN).joinToString("\n") { it.name }
        val more = deletable.size - BULK_DELETE_NAMES_SHOWN
        val body = buildString {
            append(shown)
            if (more > 0) append("\n").append(host.activity.resources.getQuantityString(R.plurals.bulk_delete_and_more, more, more))
            if (skipped.isNotEmpty()) append("\n\n").append(host.activity.getString(R.string.bulk_delete_skipping, skipped.size))
        }
        AlertDialog.Builder(host.activity)
            .setTitle(host.activity.resources.getQuantityString(R.plurals.bulk_delete_title, deletable.size, deletable.size))
            .setMessage(host.activity.getString(R.string.bulk_delete_message, body))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ -> runBulkDelete(deletable, dl) }
            .show()
    }

    private fun runBulkDelete(files: List<CameraFile>, dl: MediaSession) {
        val handles = files.map { it.opHandle }
        logLine("DELETE requested: ${files.size} files, handles " +
            handles.joinToString(" ") { "0x%08x".format(it) })
        host.toast(host.activity.resources.getQuantityString(R.plurals.bulk_deleting, files.size, files.size))
        cmdExec.execute {
            val status = runCatching { dl.deleteFiles(handles) }.getOrNull()
            host.main.post {
                when (status) {
                    0 -> {
                        logLine("DELETE OK (status 0x0000): ${files.size} files")
                        host.toast(host.activity.resources.getQuantityString(R.plurals.bulk_deleted, files.size, files.size))
                        removeFromGrid(files.map { it.path }.toSet())
                    }
                    // One command, one answer: there is no partial success to report. A no-reply may
                    // still have landed, which is why nothing is dropped from the grid here — the next
                    // list is the truth.
                    null -> { logLine("DELETE: no response (timeout / no session)."); host.toast(host.activity.getString(R.string.delete_no_response)) }
                    else -> {
                        logLine("DELETE failed: status 0x%04x for %d files".format(status, files.size))
                        host.toast(host.activity.getString(R.string.delete_failed, status))
                    }
                }
            }
        }
    }

    private companion object {
        /** How many filenames the bulk-delete confirmation names before it says "…and N more". */
        private const val BULK_DELETE_NAMES_SHOWN = 6
    }
}
