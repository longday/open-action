package io.longday.openaction.ui.main

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.longday.openaction.R
import io.longday.openaction.core.DashboardPalette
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
    private val externalNetwork: Boolean,
    private val drone: () -> Boolean,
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
) : DownloadWorker.Observer {
    private val hideProgress = Runnable { progressArea.visibility = View.GONE }
    private val speed = progressArea.requireViewById<TextView>(R.id.downloadSpeed)
    private val notice = progressArea.requireViewById<TextView>(R.id.downloadNotice)
    private val clearSpeed = Runnable { speed.text = "" }
    private val worker get() = DownloadService.active?.takeIf { it.observer === this }
    private val cancel = host.activity.requireViewById<MaterialButton>(R.id.cancelDownload)
    private val prepare = MaterialButton(host.activity)
    private data class Failure(val name: String, val reason: DownloadFailureReason, val count: Int, val preparing: Boolean)
    private var failure: Failure? = null

    init {
        val palette = DashboardPalette.forMode(AppearanceSettings.dark(progressArea.resources.configuration))
        overallText.setTextColor(palette.ink)
        speed.setTextColor(palette.blue)
        notice.setTextColor(palette.muted)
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
            val current = worker
            if (current != null) current.action(current.control.id, TransferControl.Action.CANCEL)
            else discardPending()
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
            val running = worker
            text = when {
                running != null && camera.connected -> host.activity.getString(
                    if (running.control.paused) R.string.transfer_resume else R.string.transfer_pause)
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
                CameraNetwork.Status.CONNECTED -> running?.let { !it.control.cancelled } ?: (!transfer.running && !waiting)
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
            // Release ends the gallery session. A transient rejoin replaces the request without closing it.
            queue.downloadedOriginals.clear()
            worker?.stopForRecovery()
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
        camera.downloads.start(selection(), prepare = true)?.let { launch(camera, it, saveQueue = true) }
    }

    private fun onDownloadClicked() {
        val camera = network()
        if (!camera.connected) {
            retryNetwork()
            return
        }
        worker?.let {
            val action = if (it.control.paused) TransferControl.Action.RESUME else TransferControl.Action.PAUSE
            it.action(it.control.id, action)
            return
        }
        if (transfer.running || !queue.listed) return
        val recovery = camera.downloads
        val fresh = !recovery.tracking
        val run = when {
            recovery.needsRetry -> recovery.resume(selection(), manual = true)
            recovery.resumePending -> null
            else -> recovery.start(selection())
        }
        if (run != null) launch(camera, run, fresh)
    }

    private fun discardPending() {
        val journal = DownloadJournal(host.activity, queue.cameraSource)
        DownloadWorker.io.execute { journal.clear() }
    }

    fun closeApp(finish: () -> Unit) {
        val current = DownloadService.active
        val journal = current?.journal ?: DownloadJournal(host.activity, queue.cameraSource)
        network().downloads.cancel()
        current?.action(current.control.id, TransferControl.Action.CANCEL)
        DownloadService.takeDelivery(host.activity)
        DownloadWorker.io.execute {
            journal.clear()
            host.main.post { finish() }
        }
    }

    // The AP may outlive the old activity; never start discovery or a second camera session here.
    private var returnDialog: AlertDialog? = null

    fun reattach() {
        val current = DownloadService.active ?: return
        if (current.observer != null || current.control.cancelled) return
        current.observer = this
        transfer.begin()
        val dialog = AlertDialog.Builder(host.activity)
            .setTitle(R.string.transfer_channel)
            .setMessage("")
            .setCancelable(false)
            .setPositiveButton(R.string.transfer_pause, null)
            .setNegativeButton(R.string.cancel) { _, _ ->
                current.action(current.control.id, TransferControl.Action.CANCEL)
            }.show()
        returnDialog = dialog
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            current.action(current.control.id, if (current.control.paused) TransferControl.Action.RESUME
                else TransferControl.Action.PAUSE)
        }
        progress(current)
    }

    fun detach(connection: ConnectionCoordinator) {
        val current = worker ?: return
        current.observer = null
        if (returnDialog != null) {
            returnDialog?.dismiss()
            returnDialog = null
            return
        }
        if (externalNetwork && !current.foregroundOnly) return
        current.lease = connection.detachTransfer(current::stopForRecovery)
        if (current.lease == null) current.stopForRecovery()
    }

    fun restore(snapshot: DownloadJournal.Snapshot) {
        val camera = network()
        camera.downloads.start(snapshot.jobs, snapshot.prepare)?.let { launch(camera, it) }
    }

    private fun launch(camera: CameraNetwork, run: DownloadRecovery.Run, saveQueue: Boolean = false) {
        val app = host.activity.application
        val current = DownloadWorker(app, http, queue.cameraSource, camera, run, drone(), saveQueue)
        current.observer = this
        notice.visibility = if (!current.foregroundOnly && !DownloadService.notificationsEnabled(app)) {
            View.VISIBLE
        } else View.GONE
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
        DownloadService.launch(current)
        updateFab()
    }

    override fun progress(worker: DownloadWorker) {
        if (!host.isUiAlive || worker.run.cancelled) return
        returnDialog?.let { dialog ->
            val activity = host.activity
            val count = worker.run.jobs.size
            val position = activity.resources.getQuantityString(R.plurals.overall_progress_files, count, worker.index, count)
            val bytes = activity.getString(R.string.file_progress, worker.percent,
                fmtBytes(activity, worker.bytes), fmtBytes(activity, worker.total))
            dialog.setMessage("$position\n${worker.name}\n$bytes")
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setText(
                if (worker.control.paused) R.string.transfer_resume else R.string.transfer_pause)
            return
        }
        if (network() !== worker.network) return
        val activity = host.activity
        if (worker.control.paused || worker.bytes == 0L) clearSpeed.run()
        val count = worker.run.jobs.size
        if (worker.index > 0) {
            val position = activity.resources.getQuantityString(R.plurals.overall_progress_files, count, worker.index, count)
            overallText.text = if (worker.control.paused) activity.getString(R.string.transfer_paused) + " · " + position else position
            val size = activity.getString(R.string.file_progress, worker.percent,
                fmtBytes(activity, worker.bytes), fmtBytes(activity, worker.total))
            fileText.text = activity.getString(R.string.transfer_file, worker.name, size)
        }
        worker.speed?.takeIf { worker.network.connected && !worker.control.paused }?.let {
            speed.text = activity.getString(R.string.download_speed, fmtBytes(activity, it))
            host.main.removeCallbacks(clearSpeed)
            host.main.postDelayed(clearSpeed, 2_000L)
        }
        overallBar.progress = worker.overall
        fileBar.progress = worker.percent
        if (paused != worker.control.paused) {
            paused = worker.control.paused
            updateFab()
        }
    }

    private var paused = false

    override fun retired(worker: DownloadWorker) {
        val run = worker.run
        val camera = worker.network
        val recovery = camera.downloads
        val done = recovery.finish(run)
        paused = false
        notice.visibility = View.GONE
        clearSpeed.run()
        if (returnDialog != null) {
            returnDialog?.dismiss()
            returnDialog = null
            transfer.end()
            if (!run.cancelled && !worker.unavailable && worker.failed == 0) {
                run.originals?.values?.filterNotNullTo(ArrayList<Uri>())?.takeIf { it.isNotEmpty() }?.let(openPreparation)
                worker.discardJournal()
            }
            return
        }
        if (network() !== camera || camera.request == null || !host.isUiAlive) {
            transfer.end()
            return
        }
        queue.downloadedOriginals.record(run)
        queue.dequeuePaths(done)
        if (run.cancelled) {
            showCancelled(run.originals != null)
        } else {
            val first = worker.firstFailure
            failure = first?.let { Failure(it.first, it.second, worker.failed, run.originals != null) }
            overallBar.progress = if (worker.unavailable) 0 else 100
            overallText.text = if (worker.unavailable) host.activity.getString(R.string.transfer_unavailable)
                else host.activity.getString(R.string.download_done, worker.saved, worker.skipped, worker.failed)
            fileBar.visibility = View.GONE
            fileText.visibility = if (first == null) View.GONE else View.VISIBLE
            if (first == null) host.main.postDelayed(hideProgress, 3000)
        }
        transfer.end()
        // Collect through automatic recovery, but don't withhold successes indefinitely
        // when the next attempt needs a manual retry. Never deliver the same rows twice.
        if (!run.cancelled && (!recovery.resumePending || recovery.needsRetry) && run.originals != null) {
            val available = run.originals.values.filterNotNullTo(ArrayList<Uri>())
            if (recovery.resumePending) {
                run.originals.keys.retainAll(run.interrupted)
                // A manual retry may follow a process restart. Do not deliver the first subset twice.
                val remaining = run.jobs.filterKeys { it in run.interrupted }
                DownloadWorker.io.execute { worker.journal.save(remaining, prepare = true) }
            }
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
        if (!run.cancelled && !worker.unavailable && !recovery.tracking) worker.discardJournal()
    }

    private companion object {
        const val MAX_PREPARE_FILES = 200
    }
}
