package io.longday.openaction.ui.main

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.longday.openaction.net.DownloadFailureReason
import io.longday.openaction.net.HttpClient
import io.longday.openaction.net.MediaDownloader
import io.longday.openaction.net.MediaDownloader.Result as DownloadResult
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executors

/** One writer. No View, Activity or network callback is needed to run it to completion. */
internal class DownloadWorker(
    val context: Application,
    http: HttpClient,
    val source: String,
    val network: CameraNetwork,
    val run: DownloadRecovery.Run,
    val foregroundOnly: Boolean,
    private val saveQueue: Boolean,
) : MediaDownloader.Progress {
    interface Observer {
        fun progress(worker: DownloadWorker)
        fun retired(worker: DownloadWorker)
    }
    private var screen = WeakReference<Observer>(null)
    var observer: Observer?
        get() = screen.get()
        set(value) { screen = WeakReference(value) }
    var lease: AutoCloseable? = null
    val control = TransferControl(UUID.randomUUID().toString())
    val journal = DownloadJournal(context, source)
    private val main = Handler(Looper.getMainLooper())
    private val transport = http.forDownload()
    private val keys = run.jobs.keys.toList()
    private val rate = DownloadRate()
    companion object {
        // Serialize journal disposal, restore and the next writer even across activity replacement.
        val io = Executors.newSingleThreadExecutor { Thread(it, "camera-download") }
    }
    @Volatile private var thread: Thread? = null
    private var fileSize = 0L
    private var batchSize = 0L
    private var previousOverall = -1
    private var previousFile = -1
    var started = false
        private set
    var unavailable = false
        private set
    var interrupted = false
        private set
    var name = ""
        private set
    var index = 0
        private set
    var bytes = 0L
        private set
    var total = 0L
        private set
    var speed: Long? = null
        private set
    var overall = 0
        private set
    var percent = 0
        private set
    var firstFailure: Pair<String, DownloadFailureReason>? = null
        private set
    var saved = 0
        private set
    var skipped = 0
        private set
    var failed = 0
        private set

    fun start() {
        if (started) return
        started = true
        io.execute {
            thread = Thread.currentThread()
            try {
                if (control.cancelled) return@execute
                if (saveQueue && !journal.save(run.jobs, run.originals != null)) {
                    unavailable = true
                    return@execute
                }
                val collect = run.originals?.let { originals ->
                    { i: Int, uri: Uri -> if (!run.cancelled) originals[keys[i]] = uri }
                }
                MediaDownloader(context, transport, source, ::logLine) {
                    control.checkpoint() || run.cancelled
                }.run(run.transferJobs(), this, collect)
            } catch (_: InterruptedException) {
                run.cancelled = true
            } finally {
                thread = null
                main.post { finish() }
            }
        }
    }

    fun reject() {
        unavailable = true
        finish()
    }

    private fun finish() {
        lease?.close()
        lease = null
        DownloadService.retire(this)
        val ui = observer
        observer = null
        ui?.retired(this)
        if (ui == null && !interrupted && !unavailable && !run.cancelled && failed == 0) {
            DownloadService.deliver(context, run.originals?.values?.filterNotNull())
            discardJournal()
        } else if (control.cancelled && !interrupted) discardJournal()
    }

    fun discardJournal() {
        io.execute { if (!journal.clear()) logLine("Cannot retire download queue") }
    }

    fun stopForRecovery() {
        interrupted = true
        action(control.id, TransferControl.Action.CANCEL)
    }

    fun action(id: String, command: TransferControl.Action) {
        if (!control.accept(id, command)) return
        if (control.cancelled) {
            run.cancelled = true
            transport.cancelDownload()
            thread?.interrupt()
        }
        changed(force = true)
    }

    private fun changed(force: Boolean = false) {
        observer?.progress(this)
        DownloadService.update(this, force)
    }

    override fun onStart(totalFiles: Int, totalBytes: Long) { batchSize = totalBytes }

    override fun onFileStart(index: Int, name: String, fileBytes: Long) {
        fileSize = fileBytes
        previousFile = -1
        rate.reset()
        main.post {
            this.index = index + 1
            this.name = name
            total = fileBytes
            bytes = 0
            percent = 0
            speed = null
            changed(force = true)
        }
    }

    override fun onTick(fileDone: Long, overallDone: Long) {
        val op = if (batchSize > 0) (overallDone * 100 / batchSize).coerceIn(0, 100).toInt() else 0
        val fp = if (fileSize > 0) (fileDone * 100 / fileSize).coerceIn(0, 100).toInt() else 0
        val sample = rate.sample(fileDone, SystemClock.elapsedRealtime())
        if (op == previousOverall && fp == previousFile && sample == null) return
        previousOverall = op
        previousFile = fp
        main.post {
            bytes = fileDone
            overall = op
            percent = fp
            speed = sample
            changed()
        }
    }

    override fun onFileDone(index: Int, result: DownloadResult) {
        run.record(keys[index], result)
        if (result is DownloadResult.Failed && firstFailure == null) {
            firstFailure = run.jobs.getValue(keys[index]).file.name to result.failure.reason
        }
    }

    override fun onComplete(saved: Int, skipped: Int, failed: Int) {
        this.saved = saved
        this.skipped = skipped
        this.failed = failed
    }
}
