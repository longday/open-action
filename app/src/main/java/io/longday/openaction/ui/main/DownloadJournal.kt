package io.longday.openaction.ui.main

import android.content.Context
import android.net.Uri
import androidx.annotation.WorkerThread
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.TrimRange
import io.longday.openaction.downloadPrefs
import io.longday.openaction.net.MediaDownloader
import io.longday.openaction.net.MediaDownloader.Job
import io.longday.openaction.net.downloadSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.Base64
import java.util.zip.CRC32

/** One explicit selection, not one transport attempt. Serialize calls with the download worker. */
@WorkerThread
internal class DownloadJournal(context: Context, private val camera: String) {
    private val app = context.applicationContext
    private val prefs get() = app.downloadPrefs
    private val key = "queue_$camera"

    data class Snapshot(val jobs: Map<String, Job>, val prepare: Boolean)

    // Ignore an incompatible journal without removing it or repeatedly requesting more pages.
    fun hasPending(): Boolean = read() != null

    private fun read(): DownloadQueue? = prefs.getString(key, null)?.let { DownloadQueue.decode(camera, it) }

    /** Start a NEW batch only. A second explicit export of the same trim is a new user request. */
    fun save(jobs: Map<String, Job>, prepare: Boolean): Boolean {
        if (jobs.isEmpty()) return clear()
        val queue = DownloadQueue.capture(camera, jobs, prepare)
        val encoded = try {
            queue.encode()
        } catch (_: IOException) {
            return false
        }
        val editor = prefs.edit()
        queue.items.forEach { item -> item.trimKey?.let { editor.remove(it) } }
        return editor.putString(key, encoded).commit()
    }

    fun burstLeads(): Set<String> = buildSet {
        for (item in read()?.items.orEmpty()) if (item.member) add(item.key)
    }

    /** A completely published Prepare batch needs no camera. Never hand out a partial list here. */
    fun preparedOriginals(): ArrayList<Uri>? = read()?.originals { MediaDownloader.verifiedOriginal(app, it) }

    /** Include confirmed burst members and all pages seen so far. null leaves the journal intact. */
    fun restore(files: List<CameraFile>): Snapshot? = read()?.restore(files) { item ->
        val trim = item.trimKey
        if (trim == null) MediaDownloader.verifiedOriginal(app, item.source) != null
        else MediaDownloader.publishedTrim(app, trim)
    }

    fun clear(): Boolean {
        val editor = prefs.edit()
        read()?.items?.forEach { item -> item.trimKey?.let { editor.remove(it) } }
        return editor.remove(key).commit()
    }
}

/** Only source identities are durable. Never deserialize a CameraFile or a camera connection. */
internal class DownloadQueue private constructor(
    private val camera: String,
    private val prepare: Boolean,
    val items: List<Item>,
) {
    class Item(val key: String, val source: String, val member: Boolean, val trim: TrimRange?) {
        val trimKey get() = trim?.let { MediaDownloader.trimKey(source, it) }
    }

    fun <T : Any> originals(verified: (String) -> T?): ArrayList<T>? {
        if (!prepare) return null
        val originals = ArrayList<T>(items.size)
        for (item in items) originals.add(verified(item.source) ?: return null)
        return originals
    }

    fun restore(files: List<CameraFile>, published: (Item) -> Boolean): DownloadJournal.Snapshot? {
        val manifest = files.associateBy { it.downloadSource(camera) }
        val jobs = linkedMapOf<String, Job>()
        for (item in items) {
            // Prepare must collect successful originals again in selection order, not only retry failures.
            if (!prepare && published(item)) continue
            val file = manifest[item.source] ?: return null
            jobs[item.key] = Job(file, item.trim)
        }
        return DownloadJournal.Snapshot(jobs, prepare)
    }

    fun encode(): String {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeInt(VERSION)
        out.writeUTF(camera)
        out.writeBoolean(prepare)
        out.writeInt(items.size)
        for (item in items) {
            out.writeUTF(item.key)
            out.writeUTF(item.source)
            out.writeBoolean(item.member)
            out.writeBoolean(item.trim != null)
            item.trim?.let { out.writeLong(it.startMs); out.writeLong(it.endMs) }
        }
        val body = bytes.toByteArray()
        return "${CRC32().apply { update(body) }.value}:${Base64.getEncoder().encodeToString(body)}"
    }

    companion object {
        private const val VERSION = 1

        fun capture(camera: String, jobs: Map<String, Job>, prepare: Boolean) = DownloadQueue(
            camera, prepare, jobs.map { (key, job) ->
                Item(key, job.file.downloadSource(camera), key != job.file.path, job.trim)
            },
        )

        fun decode(camera: String, encoded: String): DownloadQueue? {
            val checksum = encoded.substringBefore(':').toLongOrNull() ?: return null
            val body = try {
                Base64.getDecoder().decode(encoded.substringAfter(':'))
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (CRC32().apply { update(body) }.value != checksum) return null
            val input = DataInputStream(ByteArrayInputStream(body))
            return try {
                if (input.readInt() != VERSION || input.readUTF() != camera || camera.isBlank()) return null
                val prepare = input.readBoolean()
                val count = input.readInt()
                // Two UTF length fields and two flags per record, even before reading their contents.
                if (count !in 1..input.available() / 6) return null
                val keys = hashSetOf<String>()
                val items = List(count) {
                    val key = input.readUTF()
                    val source = input.readUTF()
                    if (key.isBlank() || !keys.add(key) || source.isBlank()) return null
                    val member = input.readBoolean()
                    val trim = if (input.readBoolean()) TrimRange(input.readLong(), input.readLong()) else null
                    if (trim != null && (trim.startMs < 0 || !trim.isValid)) return null
                    Item(key, source, member, trim)
                }
                if (input.available() != 0) return null
                DownloadQueue(camera, prepare, items)
            } catch (_: IOException) {
                null
            }
        }
    }
}
