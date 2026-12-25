package io.longday.openaction.ui.main

import io.longday.openaction.net.DownloadFailureReason
import io.longday.openaction.net.MediaDownloader.Job

/** One camera session. The worker writes its results; only the main thread retires or starts a run. */
internal class DownloadRecovery(private val link: CameraNetwork) {
    class Run(val jobs: Map<String, Job>, val request: CameraNetwork.Request, val transportRetry: Boolean) {
        // Main-thread only, separate from worker-owned results until finish().
        val removed = mutableSetOf<String>()
        val completed = mutableSetOf<String>()
        val interrupted = mutableSetOf<String>()
        @Volatile var cancelled = false

        fun record(key: String, done: Boolean, reason: DownloadFailureReason?) {
            when {
                done -> completed.add(key)
                reason == DownloadFailureReason.CANCELLED -> {
                    cancelled = true
                    interrupted.clear()
                }
                reason == DownloadFailureReason.CONNECTION_LOST && !cancelled && jobs.getValue(key).trim == null ->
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

    fun start(jobs: Map<String, Job>): Run? {
        if (active != null || !link.connected || jobs.isEmpty()) return null
        pending = null
        return Run(jobs, checkNotNull(link.request), transportRetry = false).also { active = it }
    }

    fun finish(run: Run): Set<String> {
        if (active !== run) return emptySet()
        active = null
        run.completed.removeAll(run.removed)
        run.interrupted.removeAll(run.removed)
        if (!run.cancelled && run.interrupted.isNotEmpty()) pending = run
        return run.completed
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
        return Run(jobs, checkNotNull(link.request), transportRetry = sameBinding && !manual).also { active = it }
    }
}
