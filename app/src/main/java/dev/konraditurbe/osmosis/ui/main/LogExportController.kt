package dev.konraditurbe.osmosis.ui.main

import android.content.Context
import com.google.android.material.button.MaterialButton
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.core.FileLog

internal class LogExportController(
    private val host: MainHost,
    saveLogs: MaterialButton,
) {
    init {
        // "Save logs" button (checkable outlined pill) → persist all log lines to a rotating .log file in
        // external files dir.
        val prefs = host.activity.getSharedPreferences("osmosis", Context.MODE_PRIVATE)
        saveLogs.isChecked = prefs.getBoolean("save_logs", false)
        if (saveLogs.isChecked) startFileLogging() // set state before the listener so this isn't double-fired
        saveLogs.addOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("save_logs", checked).apply()
            if (checked) {
                startFileLogging()
            } else {
                val saved = FileLog.currentFile()      // grab it before stop() nulls nothing, just to be safe
                stopFileLogging()
                if (saved != null && saved.exists() && saved.length() > 0) offerToShareLogs(saved)
            }
        }
    }

    /** Open a session log file. Shared with the background services via [FileLog], so GPS-sync lines
     *  keep landing in the file after this Activity is gone. */
    private fun startFileLogging() = FileLog.start(host.activity)

    private fun stopFileLogging() = FileLog.stop()

    /** After the user turns "Save logs" off, ask whether to send the just-closed log to Konrad. */
    private fun offerToShareLogs(log: java.io.File) {
        androidx.appcompat.app.AlertDialog.Builder(host.activity)
            .setTitle(R.string.share_logs_title)
            .setMessage(log.name)
            .setPositiveButton(R.string.share) { _, _ -> shareLogGzipped(log) }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    /** gzip the log into external cache and hand a content:// URI to the system share sheet. */
    private fun shareLogGzipped(log: java.io.File) {
        runCatching {
            val dir = java.io.File(host.activity.externalCacheDir, "shared_logs").apply { mkdirs() }
            val gz = java.io.File(dir, log.name + ".gz")
            java.util.zip.GZIPOutputStream(gz.outputStream().buffered()).use { out ->
                log.inputStream().buffered().use { it.copyTo(out) }
            }
            val uri = androidx.core.content.FileProvider.getUriForFile(
                host.activity, "${host.activity.packageName}.fileprovider", gz)
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "application/gzip"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(android.content.Intent.EXTRA_SUBJECT, host.activity.getString(R.string.logs_email_subject, log.name))
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            host.activity.startActivity(android.content.Intent.createChooser(send, host.activity.getString(R.string.share_logs_chooser)))
        }.onFailure {
            android.util.Log.e("Osmosis", "shareLogGzipped failed", it)
            android.widget.Toast.makeText(host.activity, host.activity.getString(R.string.share_logs_failed, it.message), android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
