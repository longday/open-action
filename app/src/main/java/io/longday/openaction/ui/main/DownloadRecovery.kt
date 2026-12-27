package io.longday.openaction.ui.main

import android.net.Uri
import io.longday.openaction.net.DownloadFailureReason
import io.longday.openaction.net.MediaDownloader.Job
import io.longday.openaction.net.MediaDownloader.Result as DownloadResult

/** One camera session. The worker writes its results; only the main thread retires or starts a run. */
internal class DownloadRecovery(private val link: CameraNetwork) {
    class Run(
        val jobs: Map<String, Job>,
        val request: CameraNetwork.Request,
        val transportRetry: Boolean,
        // Shared only by successive attempts of this explicit Prepare request, in selection order.
        val originals: MutableMap<String, Uri?>?,
    ) {
        // Keep the queued trim for selection matching, but never fetch a camera-side cut for preparation.
        fun transferJobs(): List<Job> = jobs.values.map {
            if (originals != null && it.trim != null) Job(it.file) else it
        }
        // Main-thread only, separate from worker-owned results until finish().
        val removed = mutableSetOf<String>()
        val completed = mutableMapOf<String, DownloadResult>()
        val interrupted = mutableSetOf<String>()
        @Volatile var cancelled = false

        fun record(key: String, result: DownloadResult) {
            // Cancel may arrive between MediaStore publication and the worker reporting success.
            if (cancelled && result is DownloadResult.Failed) return
            val reason = (result as? DownloadResult.Failed)?.failure?.reason
            when {
                reason == null -> completed[key] = result
                reason == DownloadFailureReason.CANCELLED -> {
                    cancelled = true
                    interrupted.clear()
                }
                reason == DownloadFailureReason.CONNECTION_LOST && !cancelled &&
                    (originals != null || jobs.getValue(key).trim == null) ->
                    interrupted.add(key)
            }
        }

        // A burst cell can point to another frame; favourite and other display metadata may change.
        fun matches(key: String, selected: Job?): Boolean {
            val job = jobs.getValue(key)
            return selected != null && job.file.path == selected.file.path &&
                job.file.storage == selected.file.storage && job.trim == selected.trim
        }
    }

    private var active: Run? = null
    private var pending: Run? = null
    val resumePending get() = pending != null
    val needsRetry get() = pending?.let { it.transportRetry && it.request === link.request } == true
    val tracking get() = active != null || pending != null
    val preparing get() = (active ?: pending)?.originals != null

    fun cancel() {
        // A worker may already have reported a transport error when the tap arrives.
        active?.cancelled = true
        pending = null
    }

    fun retainSelection(selected: Map<String, Job>) {
        val run = active ?: pending ?: return
        for (key in run.jobs.keys) if (!run.matches(key, selected[key])) run.removed.add(key)
        if (pending != null && run.interrupted.all { it in run.removed }) pending = null
    }

    fun start(jobs: Map<String, Job>, prepare: Boolean = false): Run? {
        if (tracking || !link.connected || jobs.isEmpty()) return null
        val originals = if (prepare) jobs.mapValuesTo(linkedMapOf<String, Uri?>()) { null } else null
        return Run(jobs, checkNotNull(link.request), transportRetry = false, originals = originals).also { active = it }
    }

    fun finish(run: Run): Set<String> {
        if (active !== run) return emptySet()
        active = null
        run.originals?.keys?.removeAll(run.removed)
        run.interrupted.removeAll(run.removed)
        if (!run.cancelled && run.interrupted.isNotEmpty()) pending = run
        // Selection edits affect dequeueing, not the record of files already published.
        val completed = run.completed.keys
        return if (run.removed.any { it in completed }) completed - run.removed else completed
    }

    /** One delayed transport retry per binding, independent of the AP rejoin budget. */
    fun resume(selected: Map<String, Job>, timer: Run? = null, manual: Boolean = false): Run? {
        val previous = pending ?: return null
        if (!link.connected || (timer != null && timer !== previous)) return null
        val sameBinding = previous.request === link.request
        if (sameBinding && !manual && (timer == null || previous.transportRetry)) return null
        pending = null
        val jobs = selected.filter { (key, job) ->
            key in previous.interrupted && key !in previous.removed && previous.matches(key, job)
        }
        if (jobs.isEmpty()) return null
        return Run(jobs, checkNotNull(link.request), transportRetry = sameBinding && !manual,
            originals = previous.originals).also { active = it }
    }
}
