package io.longday.openaction.ui.main

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import io.longday.openaction.cameraPrefs
import android.widget.CompoundButton
import androidx.core.content.edit
import io.longday.openaction.R
import io.longday.openaction.core.FileLog
import io.longday.openaction.core.LogFolder
import java.io.File
import java.util.zip.GZIPOutputStream

internal class LogExportController(
    private val host: MainHost,
    private val saveLogs: CompoundButton,
    private val showFolder: (String) -> Unit,
) {
    private val folder = host.activity.registerForActivityResult(object : ActivityResultContracts.OpenDocumentTree() {
        // The log is open all the time, and a cloud folder may get it only when it closes.
        override fun createIntent(context: Context, input: Uri?) =
            super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
    }) { chosen ->
        if (chosen != null) runCatching { LogFolder.choose(host.activity, chosen) }.onSuccess {
            stopFileLogging()
            if (saveLogs.isChecked) startFileLogging() else saveLogs.isChecked = true
        }.onFailure {
            FileLog.failure("Logs: keep access to the folder", it)
            host.toast(host.activity.getString(R.string.log_folder_failed))
        }
        refresh()
    }

    fun chooseFolder() {
        runCatching { folder.launch(LogFolder.chosen(host.activity)) }.onFailure {
            FileLog.failure("Logs: choose a folder", it)
            host.toast(host.activity.getString(R.string.log_folder_failed))
        }
    }

    fun refresh() {
        val chosen = LogFolder.chosen(host.activity)
        showFolder(host.activity.getString(when {
            FileLog.folderFailed -> R.string.log_folder_failed
            chosen == null -> R.string.log_folder_none
            else -> R.string.log_folder
        }, chosen?.let(LogFolder::label)))
    }

    init {
        // "Save logs" button (checkable outlined pill) → persist all log lines to a rotating .log file in
        // external files dir.
        val prefs = host.activity.cameraPrefs
        saveLogs.isChecked = prefs.getBoolean("save_logs", false)
        if (saveLogs.isChecked) startFileLogging() // set state before the listener so this isn't double-fired
        saveLogs.setOnCheckedChangeListener { _, checked ->
            prefs.edit { putBoolean("save_logs", checked) }
            if (checked) {
                startFileLogging()
                if (LogFolder.chosen(host.activity) == null) chooseFolder()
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

    private fun offerToShareLogs(log: File) {
        AlertDialog.Builder(host.activity)
            .setTitle(R.string.share_logs_title)
            .setMessage(log.name)
            .setPositiveButton(R.string.share) { _, _ -> shareLogGzipped(log) }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    /** gzip the log into external cache and hand a content:// URI to the system share sheet. */
    private fun shareLogGzipped(log: File) {
        runCatching {
            val dir = File(host.activity.externalCacheDir, "shared_logs").apply { mkdirs() }
            val gz = File(dir, log.name + ".gz")
            GZIPOutputStream(gz.outputStream().buffered()).use { out ->
                log.inputStream().buffered().use { it.copyTo(out) }
            }
            val uri = FileProvider.getUriForFile(
                host.activity, "${host.activity.packageName}.fileprovider", gz)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/gzip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, host.activity.getString(R.string.logs_email_subject, log.name))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            host.activity.startActivity(Intent.createChooser(send, host.activity.getString(R.string.share_logs_chooser)))
        }.onFailure {
            Log.e("Open Action", "shareLogGzipped failed", it)
            Toast.makeText(host.activity, host.activity.getString(R.string.share_logs_failed, it.message), Toast.LENGTH_LONG).show()
        }
    }
}
