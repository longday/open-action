package dev.konraditurbe.osmosis.ui.main

import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.net.DownloadFailure
import dev.konraditurbe.osmosis.net.DownloadFailureReason
import dev.konraditurbe.osmosis.net.HttpClient
import dev.konraditurbe.osmosis.net.MediaDownloader

internal fun reasonStringRes(reason: DownloadFailureReason): Int = when (reason) {
    DownloadFailureReason.CONNECTION_LOST -> R.string.download_reason_connection_lost
    DownloadFailureReason.STORAGE_FULL -> R.string.download_reason_storage_full
    DownloadFailureReason.PERMISSION_DENIED -> R.string.download_reason_permission_denied
    DownloadFailureReason.CAMERA_BUSY -> R.string.download_reason_camera_busy
    DownloadFailureReason.UNSUPPORTED -> R.string.download_reason_unsupported
    DownloadFailureReason.CANCELLED -> R.string.download_reason_cancelled
    DownloadFailureReason.UNKNOWN -> R.string.download_reason_unknown
}

internal class TransferGate {
    // One download run at a time. Without this every tap on Download spawned another thread over the
    // same jobs: otherwise we got N MediaDownloaders opening the
    // SAME MediaStore URI "rw", each seeking to the shared statSize — three writers racing on one
    // file and three transfers competing for the camera's AP, for one file's worth of progress.
    private var downloadRunning = false
    val running get() = downloadRunning
    lateinit var onChanged: () -> Unit

    fun begin() {
        downloadRunning = true
        onChanged()
    }

    fun end() {
        downloadRunning = false
        onChanged()
    }
}

internal class DownloadCoordinator(
    private val host: MainHost,
    private val http: HttpClient,
    private val queue: GalleryQueue,
    private val transfer: TransferGate,
    private val consumeResume: () -> Boolean,
    private val updateBulkDeleteFab: () -> Unit,
    private val overallBar: ProgressBar,
    private val fileBar: ProgressBar,
    private val overallText: TextView,
    private val fileText: TextView,
    private val progressArea: View,
    private val fabDownload: ExtendedFloatingActionButton,
) {
    private val hideProgress = Runnable { progressArea.visibility = View.INVISIBLE }

    init {
        fabDownload.setOnClickListener { onDownloadClicked() }
        transfer.onChanged = ::updateFab
    }

    /** Reflect the queued count on the Download FAB: "Download", "Download (1)", "Download (2)", … */
    fun updateFab() {
        val n = queue.selectedCount()
        fabDownload.apply {
            text = when {
                transfer.running -> host.activity.getString(R.string.download_running)
                n > 0 -> host.activity.getString(R.string.download_count, n)
                else -> host.activity.getString(R.string.download)
            }
            // Belt to the guard's braces: the guard is what actually prevents a second run, this
            // just stops the button looking tappable while one is in flight.
            isEnabled = !transfer.running
        }
        updateBulkDeleteFab()
    }

    /**
     * Pick a transfer back up after the AP dropped and we got it back.
     *
     * Only fires when the previous run has actually finished — the loss and the rejoin race each
     * other, so this is called from both the rejoin and the run's teardown and whichever lands last
     * does the work. Failed items are still queued (`dequeuePaths` only drops what landed), and
     * `downloadOne` resumes from the partial file's size, so this continues rather than restarts.
     */
    fun resumeAfterRejoin() {
        if (transfer.running || !consumeResume()) return
        if (queue.selectedCount() == 0) return
        logLine("resuming interrupted download after the WiFi rejoin")
        onDownloadClicked()
    }

    private fun onDownloadClicked() {
        // Re-entrancy guard. Main-thread confined, so a plain read/write is enough.
        if (transfer.running) {
            logLine("Download already running — ignoring the extra tap.")
            return
        }
        if (!queue.listed) run { logLine("Nothing listed yet — tap Offload first."); return }
        val jobs = queue.selectedEntries().map { MediaDownloader.Job(it.first, it.second) }
        // Queue keys parallel to [jobs] — used to drop each cell from the queue once it lands. Bursts queue
        // under the lead's path (the map key), which is NOT job.file.path, so we map by index, not by file.
        val keys = queue.selectedKeys()
        if (jobs.isEmpty()) {
            logLine("No files queued (tap a cell to preview + queue).")
            return
        }
        val trimmed = jobs.count { it.trim != null }
        logLine("Downloading ${jobs.size} item(s)${if (trimmed > 0) " ($trimmed trimmed)" else ""} to gallery...")
        val doneKeys = java.util.Collections.synchronizedList(mutableListOf<String>())
        val listener = object : MediaDownloader.Progress {
            private var totalBytes = 0L
            private var fileTotal = 0L
            private var count = 0
            private var lastO = -1
            private var lastF = -1

            private var currentName = ""
            private var firstFailure: Pair<String, DownloadFailureReason>? = null

            override fun onFileDone(index: Int, done: Boolean, failure: DownloadFailure?) {
                if (done) keys.getOrNull(index)?.let { doneKeys.add(it) }
                if (failure != null) {
                    if (firstFailure == null) firstFailure = currentName to failure.reason
                    logLine("fail $currentName: ${failure.reason} (${failure.detail})")
                }
            }

            override fun onStart(totalFiles: Int, totalBytes: Long) {
                this.totalBytes = totalBytes; count = totalFiles
                host.main.post {
                    progressArea.visibility = View.VISIBLE
                    overallText.text = host.activity.getString(R.string.overall_progress_bytes, totalFiles, fmtBytes(host.activity, totalBytes))
                    overallBar.progress = 0; fileBar.progress = 0
                }
            }

            override fun onFileStart(index: Int, name: String, fileBytes: Long) {
                currentName = name
                fileTotal = fileBytes; lastF = -1
                host.main.post {
                    overallText.text = host.activity.getString(R.string.overall_progress_files, index + 1, count)
                    fileText.text = name; fileBar.progress = 0
                }
            }

            override fun onTick(fileDone: Long, overallDone: Long) {
                val op = if (totalBytes > 0) (overallDone * 100 / totalBytes).toInt() else 0
                val fp = if (fileTotal > 0) (fileDone * 100 / fileTotal).toInt() else 0
                if (op == lastO && fp == lastF) return
                lastO = op; lastF = fp
                host.main.post {
                    overallBar.progress = op
                    fileBar.progress = fp
                    fileText.text = host.activity.getString(R.string.file_progress, fp, fmtBytes(host.activity, fileDone), fmtBytes(host.activity, fileTotal))
                }
            }

            override fun onComplete(saved: Int, skipped: Int, failed: Int) {
                host.main.post {
                    // Everything now on the device leaves the queue (saved + already-present); only
                    // failed/paused items stay so a later Download resumes them.
                    queue.dequeuePaths(doneKeys.toList())
                    updateFab()
                    overallBar.progress = 100
                    overallText.text = host.activity.getString(R.string.download_done, saved, skipped, failed)
                    val first = firstFailure
                    if (first == null) {
                        fileText.text = ""
                        host.main.postDelayed(hideProgress, 3000)
                    } else {
                        val reason = host.activity.getString(reasonStringRes(first.second))
                        val line = host.activity.getString(R.string.download_failure_line, first.first, reason)
                        fileText.text = if (failed == 1) line else {
                            val more = failed - 1
                            val suffix = host.activity.resources.getQuantityString(R.plurals.download_failure_more, more, more)
                            "$line $suffix"
                        }
                    }
                }
                logLine("DONE: $saved saved, $skipped skipped, $failed failed")
            }
        }
        // A previous success must not hide this run, even during the initial size probes.
        host.main.removeCallbacks(hideProgress)
        fileText.text = ""
        overallText.text = host.activity.getString(R.string.download_running)
        transfer.begin()
        Thread {
            try {
                MediaDownloader(host.activity, http, ::logLine).run(jobs, listener)
            } finally {
                // In a finally, not in onComplete: a throw anywhere in the run would otherwise wedge
                // the guard on and leave Download dead for the rest of the session.
                host.main.post {
                    transfer.end()
                    resumeAfterRejoin()
                }
            }
        }.start()
    }
}
