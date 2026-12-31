package io.longday.openaction.core

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.content.edit
import androidx.core.net.toUri
import io.longday.openaction.cameraPrefs
import java.io.Writer

/** The folder the owner chose for the logs. The app adds one file per day there and never deletes any. */
internal object LogFolder {
    private const val KEY = "log_folder"
    private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    fun chosen(ctx: Context): Uri? = ctx.cameraPrefs.getString(KEY, null)?.toUri()

    fun choose(ctx: Context, folder: Uri) {
        val resolver = ctx.contentResolver
        resolver.takePersistableUriPermission(folder, ACCESS)
        val previous = chosen(ctx)
        ctx.cameraPrefs.edit { putString(KEY, folder.toString()) }
        if (previous != null && previous != folder) {
            runCatching { resolver.releasePersistableUriPermission(previous, ACCESS) }
                .onFailure { FileLog.failure("Logs: release the previous folder", it) }
        }
    }

    /** For example Documents/Logs. */
    fun label(folder: Uri): String = DocumentsContract.getTreeDocumentId(folder).substringAfter(':')

    /** Opens the file of [day] to append to it. Talks to another process, so not on the main thread. */
    fun open(resolver: ContentResolver, folder: Uri, day: String): Writer {
        val root = DocumentsContract.getTreeDocumentId(folder)
        val name = "open_action_$day.log"
        var existing: String? = null
        checkNotNull(resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(folder, root),
            arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID), null, null, null)) { "no answer" }.use {
            while (existing == null && it.moveToNext()) if (it.getString(0) == name) existing = it.getString(1)
        }
        val file = existing?.let { DocumentsContract.buildDocumentUriUsingTree(folder, it) }
            // A text type could add .txt to the name.
            ?: checkNotNull(DocumentsContract.createDocument(resolver,
                DocumentsContract.buildDocumentUriUsingTree(folder, root), "application/octet-stream", name)) { "file not created" }
        return checkNotNull(resolver.openOutputStream(file, "wa")) { "file not opened" }.bufferedWriter()
    }
}
