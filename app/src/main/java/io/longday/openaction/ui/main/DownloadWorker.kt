package io.longday.openaction.ui.main

import android.content.Context
import android.net.Uri
import android.os.Handler
import io.longday.openaction.net.HttpClient
import io.longday.openaction.net.MediaDownloader

/** One writer until main-thread retirement, including while cancellation is in flight. */
internal class DownloadWorker(private val main: Handler) {
    private var active: Thread? = null
    private var client: HttpClient? = null

    fun stop() {
        client?.cancelDownload()
        active?.interrupt()
    }

    fun start(
        context: Context,
        http: HttpClient,
        camera: String,
        run: DownloadRecovery.Run,
        jobs: List<MediaDownloader.Job>,
        keys: List<String>,
        listener: MediaDownloader.Progress,
        finish: () -> Unit,
    ) {
        check(active == null)
        val transport = http.forDownload()
        client = transport
        val thread = Thread {
            try {
                val collect = run.originals?.let { originals ->
                    { index: Int, uri: Uri -> if (!run.cancelled) originals[keys[index]] = uri }
                }
                MediaDownloader(context, transport, camera, ::logLine) { run.cancelled }.run(jobs, listener, collect)
            } finally {
                main.post {
                    active = null
                    client = null
                    finish()
                }
            }
        }
        active = thread
        thread.start()
    }
}
