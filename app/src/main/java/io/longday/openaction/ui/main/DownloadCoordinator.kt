package io.longday.openaction.ui.main

import android.content.res.ColorStateList
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.longday.openaction.R
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.net.DownloadFailure
import io.longday.openaction.net.DownloadFailureReason
import io.longday.openaction.net.HttpClient
import io.longday.openaction.net.MediaDownloader
import io.longday.openaction.ui.AppearanceSettings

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
    private val network: () -> CameraNetwork,
    private val retryNetwork: () -> Unit,
    private val updateBulkDeleteFab: (Boolean) -> Unit,
    private val overallBar: ProgressBar,
    private val fileBar: ProgressBar,
    private val overallText: TextView,
    private val fileText: TextView,
    private val progressArea: View,
    private val fabDownload: MaterialButton,
    private val openPreparation: (ArrayList<Uri>) -> Unit,
) {
    private val hideProgress = Runnable { progressArea.visibility = View.GONE }
    private val speed = progressArea.requireViewById<TextView>(R.id.downloadSpeed)
    private val clearSpeed = Runnable { speed.text = "" }
    private var worker: Thread? = null
    private var transferHttp: HttpClient? = null
    private val cancel = host.activity.requireViewById<MaterialButton>(R.id.cancelDownload)
    private val prepare = MaterialButton(host.activity)
    private data class Failure(val name: String, val reason: DownloadFailureReason, val count: Int, val preparing: Boolean)
    private var failure: Failure? = null

    init {
        val palette = DashboardPalette.forMode(AppearanceSettings.dark(progressArea.resources.configuration))
        overallText.setTextColor(palette.ink)
        speed.setTextColor(palette.blue)
        fileText.setTextColor(palette.muted)
        for (bar in arrayOf(overallBar, fileBar)) {
            bar as LinearProgressIndicator
            bar.trackColor = palette.selected
            bar.setIndicatorColor(if (bar === overallBar) palette.blue else palette.onConnected)
        }
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf())
        val label = ColorStateList(states, intArrayOf(palette.muted, palette.onBlue))
        fabDownload.backgroundTintList = ColorStateList(states, intArrayOf(palette.selected, palette.blue))
        fabDownload.setTextColor(label)
        fabDownload.iconTint = label
        fabDownload.rippleColor = ColorStateList.valueOf(palette.ripple)
        fabDownload.setOnClickListener { onDownloadClicked() }
        prepare.apply {
            setText(R.string.gallery_prepare)
            isAllCaps = false
            visibility = View.GONE
            cornerRadius = fabDownload.cornerRadius
            backgroundTintList = ColorStateList.valueOf(palette.selected)
            setTextColor(palette.blue)
            rippleColor = fabDownload.rippleColor
            setOnClickListener { onPrepareClicked() }
        }
        // A separate row in portrait leaves room for localized Download and Delete counts.
        // GalleryCoordinator also arranges this child alongside the actions in landscape.
        host.activity.requireViewById<LinearLayout>(R.id.galleryFooter).addView(prepare, 1)
        cancel.backgroundTintList = ColorStateList.valueOf(palette.recording)
        cancel.setTextColor(palette.warning)
        cancel.rippleColor = ColorStateList.valueOf(palette.ripple)
        cancel.setOnClickListener {
            val recovery = network().downloads
            val preparing = recovery.preparing
            recovery.cancel()
            transferHttp?.cancelDownload()
            worker?.interrupt()
            cancel.isEnabled = false
            showCancelled(preparing)
            updateFab()
        }
        transfer.onChanged = ::updateFab
    }

    private fun failureHint(reason: DownloadFailureReason, preparing: Boolean): String {
        val action = if (preparing) prepare.text else host.activity.getString(R.string.download)
        return host.activity.getString(reasonStringRes(reason), action)
    }

    private fun renderFailure(first: Failure, camera: CameraNetwork) {
        val retry = first.reason == DownloadFailureReason.CONNECTION_LOST && camera.downloads.resumePending
        val reason = when {
            !retry -> failureHint(first.reason, first.preparing)
            !fabDownload.isEnabled -> fabDownload.text
            else -> host.activity.getString(reasonStringRes(first.reason), fabDownload.text)
        }
        val line = host.activity.getString(R.string.download_failure_line, first.name, reason)
        fileText.text = if (first.count == 1) line else {
            val more = first.count - 1
            val suffix = host.activity.resources.getQuantityString(R.plurals.download_failure_more, more, more)
            "$line $suffix"
        }
    }

    private fun showCancelled(preparing: Boolean) {
        failure = null
        clearSpeed.run()
        overallText.text = failureHint(DownloadFailureReason.CANCELLED, preparing)
        fileText.visibility = View.GONE
        fileBar.visibility = View.GONE
        overallBar.visibility = View.GONE
        progressArea.visibility = View.VISIBLE
        host.main.removeCallbacks(hideProgress)
        host.main.postDelayed(hideProgress, 3000)
    }

    /** Reflect the queued count on the Download FAB: "Download", "Download (1)", "Download (2)", … */
    fun updateFab() {
        val n = queue.selectedCount()
        val camera = network()
        val waiting = camera.downloads.resumePending && !camera.downloads.needsRetry
        fabDownload.apply {
            text = when {
                camera.status == CameraNetwork.Status.DISCONNECTED -> host.activity.getString(R.string.camera_wifi_retry)
                camera.status == CameraNetwork.Status.RECONNECTING -> host.activity.getString(R.string.camera_wifi_reconnecting)
                camera.downloads.needsRetry -> host.activity.getString(R.string.camera_download_retry)
                waiting -> host.activity.getString(R.string.camera_download_retrying)
                transfer.running -> host.activity.getString(R.string.download_running)
                n > 0 -> host.activity.getString(R.string.download_count, n)
                else -> host.activity.getString(R.string.download)
            }
            isEnabled = when (camera.status) {
                CameraNetwork.Status.DISCONNECTED -> camera.request != null
                CameraNetwork.Status.RECONNECTING -> false
                CameraNetwork.Status.CONNECTED -> !transfer.running && !waiting
            }
        }
        val showCancel = transfer.running || waiting
        prepare.visibility = if (n > 0 && camera.connected && !transfer.running && !camera.downloads.tracking) {
            View.VISIBLE
        } else View.GONE
        cancel.visibility = if (showCancel) View.VISIBLE else View.GONE
        if (!transfer.running) cancel.isEnabled = true
        if (!transfer.running) failure?.let { renderFailure(it, camera) }
        updateBulkDeleteFab(showCancel)
    }

    private fun selection(): Map<String, MediaDownloader.Job> {
        val entries = queue.selectedEntries()
        // A burst is queued under its lead's path, not necessarily the downloaded frame's path.
        return buildMap(entries.size) {
            queue.selectedKeys().forEachIndexed { i, key ->
                val (file, trim) = entries[i]
                put(key, MediaDownloader.Job(file, trim))
            }
        }
    }

    fun onQueueChanged() {
        val recovery = network().downloads
        if (recovery.tracking) recovery.retainSelection(selection())
        updateFab()
    }

    fun onNetworkChanged() {
        if (!network().connected) clearSpeed.run()
        if (network().request == null) {
            worker?.interrupt()
            host.main.removeCallbacks(hideProgress)
            hideProgress.run()
        }
        updateFab()
        resumeAfterRejoin()
    }

    /** Called on both bind and worker exit; only the last to arrive can claim interrupted work. */
    fun resumeAfterRejoin() {
        val camera = network()
        if (transfer.running || !camera.connected || !camera.downloads.resumePending) return
        camera.downloads.resume(selection())?.let { launch(camera, it) }
    }

    private fun onPrepareClicked() {
        val camera = network()
        if (!camera.connected || transfer.running || camera.downloads.tracking || !queue.listed) return
        // Only numeric MediaStore URIs cross Binder. Bound the batch before starting any transfers.
        if (queue.selectedCount() > MAX_PREPARE_FILES) {
            host.toast(host.activity.getString(R.string.gallery_prepare_limit, MAX_PREPARE_FILES))
            return
        }
        camera.downloads.start(selection(), prepare = true)?.let { launch(camera, it) }
    }

    private fun onDownloadClicked() {
        val camera = network()
        if (!camera.connected) {
            retryNetwork()
            return
        }
        if (transfer.running || !queue.listed) return
        val recovery = camera.downloads
        val run = when {
            recovery.needsRetry -> recovery.resume(selection(), manual = true)
            recovery.resumePending -> null
            else -> recovery.start(selection())
        }
        if (run != null) launch(camera, run)
    }

    private fun launch(camera: CameraNetwork, run: DownloadRecovery.Run) {
        val jobs = run.transferJobs()
        val keys = run.jobs.keys.toList()
        val trimmed = jobs.count { it.trim != null }
        logLine("Downloading ${jobs.size} item(s)${if (trimmed > 0) " ($trimmed trimmed)" else ""} to gallery...")
        fun render(action: () -> Unit) {
            host.main.post {
                if (network() === camera && camera.request != null && host.isUiAlive && !run.cancelled) action()
            }
        }
        val listener = object : MediaDownloader.Progress {
            private var totalBytes = 0L
            private var fileTotal = 0L
            private var count = 0
            private var lastO = -1
            private var lastF = -1
            private val rate = DownloadRate()

            private var currentName = ""
            private var firstFailure: Pair<String, DownloadFailureReason>? = null

            override fun onFileDone(index: Int, done: Boolean, failure: DownloadFailure?) {
                run.record(keys[index], done, failure?.reason)
                if (failure != null) {
                    if (firstFailure == null) firstFailure = currentName to failure.reason
                    logLine("fail $currentName: ${failure.reason} (${failure.detail})")
                }
            }

            override fun onStart(totalFiles: Int, totalBytes: Long) {
                this.totalBytes = totalBytes; count = totalFiles
                render {
                    overallText.text = host.activity.getString(R.string.overall_progress_bytes, totalFiles, fmtBytes(host.activity, totalBytes))
                }
            }

            override fun onFileStart(index: Int, name: String, fileBytes: Long) {
                currentName = name
                fileTotal = fileBytes; lastF = -1
                rate.reset()
                render {
                    clearSpeed.run()
                    overallText.text = host.activity.resources.getQuantityString(R.plurals.overall_progress_files, count, index + 1, count)
                    fileText.text = name; fileBar.progress = 0
                }
            }

            override fun onTick(fileDone: Long, overallDone: Long) {
                val op = if (totalBytes > 0) (overallDone * 100 / totalBytes).toInt() else 0
                val fp = if (fileTotal > 0) (fileDone * 100 / fileTotal).toInt() else 0
                val bytesPerSecond = rate.sample(fileDone, SystemClock.elapsedRealtime())
                if (op == lastO && fp == lastF && bytesPerSecond == null) return
                lastO = op; lastF = fp
                render {
                    if (bytesPerSecond != null && camera.connected) {
                        speed.text = host.activity.getString(R.string.download_speed, fmtBytes(host.activity, bytesPerSecond))
                        host.main.removeCallbacks(clearSpeed)
                        host.main.postDelayed(clearSpeed, 2_000L)
                    }
                    overallBar.progress = op
                    fileBar.progress = fp
                    fileText.text = host.activity.getString(R.string.file_progress, fp, fmtBytes(host.activity, fileDone), fmtBytes(host.activity, fileTotal))
                }
            }

            override fun onComplete(saved: Int, skipped: Int, failed: Int) {
                render {
                    clearSpeed.run()
                    overallBar.progress = 100
                    overallText.text = host.activity.getString(R.string.download_done, saved, skipped, failed)
                    val first = firstFailure
                    fileBar.visibility = View.GONE
                    fileText.visibility = if (first == null) View.GONE else View.VISIBLE
                    if (first == null || first.second == DownloadFailureReason.CANCELLED) {
                        host.main.postDelayed(hideProgress, 3000)
                    }
                    failure = first?.let { Failure(it.first, it.second, failed, run.originals != null) }
                }
                logLine("DONE: $saved saved, $skipped skipped, $failed failed")
            }
        }
        // A previous success must not hide this run, even during the initial size probes.
        failure = null
        host.main.removeCallbacks(hideProgress)
        clearSpeed.run()
        fileText.text = ""
        fileText.visibility = View.VISIBLE
        fileBar.visibility = View.VISIBLE
        overallBar.visibility = View.VISIBLE
        cancel.isEnabled = true
        overallBar.progress = 0
        fileBar.progress = 0
        overallText.text = host.activity.getString(R.string.download_running)
        progressArea.visibility = View.VISIBLE
        transfer.begin()
        val client = http.forDownload()
        transferHttp = client
        worker = Thread {
            try {
                val collect = run.originals?.let { originals ->
                    { index: Int, uri: Uri -> originals[keys[index]] = uri }
                }
                MediaDownloader(host.activity, client, ::logLine) { run.cancelled }.run(jobs, listener, collect)
            } finally {
                // In a finally, not in onComplete: a throw anywhere in the run would otherwise wedge
                // the guard on and leave Download dead for the rest of the session.
                host.main.post {
                    worker = null
                    transferHttp = null
                    val recovery = camera.downloads
                    val done = recovery.finish(run)
                    if (network() === camera && camera.request != null) queue.dequeuePaths(done)
                    transfer.end()
                    if (network() !== camera || camera.request == null || !host.isUiAlive) return@post
                    // Collect through automatic recovery, but don't withhold successes indefinitely
                    // when the next attempt needs a manual retry. Never deliver the same rows twice.
                    if (!run.cancelled && (!recovery.resumePending || recovery.needsRetry) && run.originals != null) {
                        val available = run.originals.values.filterNotNullTo(ArrayList<Uri>())
                        if (recovery.resumePending) run.originals.keys.retainAll(run.interrupted)
                        if (available.isNotEmpty()) openPreparation(available)
                    }
                    resumeAfterRejoin()
                    // An HTTP failure may precede onLost, or the AP may never drop. Give the
                    // transport one delayed opportunity without claiming a Wi-Fi disconnect.
                    if (camera.connected && recovery.resumePending && !recovery.needsRetry) {
                        host.main.postDelayed({
                            if (network() === camera && camera.connected && !transfer.running && host.isUiAlive) {
                                recovery.resume(selection(), timer = run)?.let { launch(camera, it) }
                            }
                        }, 2_000L)
                    }
                }
            }
        }.also { it.start() }
    }

    private companion object {
        const val MAX_PREPARE_FILES = 200
    }
}
