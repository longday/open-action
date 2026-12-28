package io.longday.openaction.net

import io.longday.openaction.downloadPrefs
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.edit
import androidx.core.net.toUri
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.TrimRange
import io.longday.openaction.core.urlPath
import java.io.FileOutputStream
import java.io.InputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Downloads camera files into shared media collections (Movies/Pictures/Download → /Open Action).
 *
 * Whole files stream to a pending MediaStore item with progress + resume (interrupted items reopen,
 * seek to their current length, and Range-request the remainder). Trimmed jobs instead re-mux a time
 * window off the full-res clip with MediaExtractor → MediaMuxer: a keyframe-aligned stream copy (no
 * re-encode) that, because MediaExtractor range-fetches, pulls only the window's bytes off the camera.
 */
class MediaDownloader(
    private val context: Context,
    private val http: HttpClient,
    private val camera: String,
    private val log: (String) -> Unit,
    private val cancelled: () -> Boolean,
) {
    /** One queued download: a whole file, or a trimmed time window of it. */
    data class Job(val file: CameraFile, val trim: TrimRange? = null)

    interface Progress {
        fun onStart(totalFiles: Int, totalBytes: Long)
        fun onFileStart(index: Int, name: String, fileBytes: Long)
        fun onTick(fileDone: Long, overallDone: Long)
        fun onFileDone(index: Int, result: Result)
        fun onComplete(saved: Int, skipped: Int, failed: Int)
    }

    sealed interface Result {
        object Original : Result
        object Trimmed : Result
        object Existing : Result
        class Failed(val failure: DownloadFailure) : Result
    }

    private fun failed(stage: FailureStage, e: Throwable): Result.Failed {
        val reason = classifyDownloadFailure(stage, e)
        return Result.Failed(DownloadFailure(reason, e.toString()))
    }

    private fun checkInterrupted() {
        if (cancelled() || Thread.currentThread().isInterrupted) throw InterruptedException()
    }

    private val prefs get() = context.downloadPrefs

    fun run(jobs: List<Job>, p: Progress, onOriginal: ((Int, Uri) -> Unit)? = null) {
        val sizes = jobs.map {
            if (cancelled() || Thread.currentThread().isInterrupted) return
            // Preparation may be entirely local. Don't contact the camera just for a progress estimate.
            if (onOriginal != null) it.file.sizeBytes.coerceAtLeast(0L) else estimateBytes(it)
        }
        p.onStart(jobs.size, sizes.sum())
        var overallBase = 0L
        var saved = 0; var skipped = 0; var failed = 0
        for ((i, job) in jobs.withIndex()) {
            if (cancelled()) break
            val sz = sizes[i]
            p.onFileStart(i, displayName(job), sz)
            val tick = { done: Long ->
                checkInterrupted()
                p.onTick(done, overallBase + done)
            }
            val r = try {
                checkInterrupted()
                if (job.trim != null) downloadTrimmed(job.file, job.trim, tick)
                else downloadOne(job.file, tick, onOriginal?.let { emit -> { uri -> emit(i, uri) } })
            } catch (e: Exception) {
                failed(FailureStage.OTHER, e)
            }
            when (r) {
                Result.Original, Result.Trimmed -> saved++
                Result.Existing -> skipped++
                is Result.Failed -> failed++
            }
            val failure = (r as? Result.Failed)?.failure
            p.onFileDone(i, r)
            if (failure?.reason == DownloadFailureReason.CANCELLED) break
            overallBase += sz
        }
        p.onComplete(saved, skipped, failed)
    }

    /** Full remote size for whole jobs; a duration-proportional estimate for trims (for the bars). Both
     *  size and duration come from the DUML manifest; HTTP HEAD only guards a record we couldn't size. */
    private fun estimateBytes(job: Job): Long {
        val full = (if (job.file.sizeBytes > 0) job.file.sizeBytes else http.head(job.file.urlPath())).coerceAtLeast(0L)
        val trim = job.trim ?: return full
        if (full <= 0) return 0L
        val durMs = job.file.durationSec * 1000L
        return if (durMs > 0) (full * trim.durationMs / durMs).coerceAtLeast(1L) else full
    }

    private fun displayName(job: Job): String =
        if (job.trim == null) job.file.name else trimmedName(job.file, job.trim)

    private fun trimmedName(f: CameraFile, trim: TrimRange): String =
        "${f.name.substringBeforeLast('.')}_${trim.startMs / 1000}-${trim.endMs / 1000}s.${f.ext}"

    // ---- whole-file download (resumable) ------------------------------------

    private fun openPending(uri: Uri): ParcelFileDescriptor =
        context.contentResolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot open $uri")

    private fun rowExists(uri: Uri): Boolean? = try {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)
            ?.use { it.moveToFirst() }
    } catch (e: Exception) {
        // An inconclusive probe must never discard a partial file or mask the open failure.
        log("Cannot check $uri: $e")
        null
    }

    private fun downloadOne(f: CameraFile, tick: (Long) -> Unit, onOriginal: ((Uri) -> Unit)?): Result {
        val source = f.downloadSource(camera)
        val key = "dl_$source"
        // Manifest size is an estimate. Only a complete HTTP body can authorize publication.
        val completedKey = "dl_complete_$source"
        val expectedKey = "dl_expected_$source"
        fun acknowledge(uri: Uri, bytes: Long) {
            val name = publishedName(uri)
            prefs.edit {
                remove(key)
                remove(completedKey)
                remove(expectedKey)
                putString("saved_uri_$source", uri.toString())
                putString("saved_name_$source", name)
                putLong("saved_bytes_$source", bytes)
                putString("source_$uri", source)
            }
        }
        var changedPublication = false
        var pending = prefs.getString(key, null)?.toUri()
        pending?.let { uri ->
            val bytes = prefs.getLong(completedKey, -1L)
            if (prefs.getString("source_$uri", null) != source) {
                return failed(FailureStage.GALLERY, IOException("Unverified pending source"))
            }
            when (publication(context, uri, bytes)) {
                ResumeRow.PENDING -> Unit
                ResumeRow.MISSING -> pending = null
                ResumeRow.CHANGED -> {
                    // The user owns the edited row. Never append, delete it or match it by filename.
                    prefs.edit { remove(key); remove(completedKey); remove(expectedKey) }
                    pending = null
                    changedPublication = true
                }
                ResumeRow.UNVERIFIED -> return failed(FailureStage.GALLERY, IOException("Unverified published item"))
                ResumeRow.PUBLISHED -> {
                    acknowledge(uri, bytes)
                    onOriginal?.invoke(uri)
                    return Result.Existing
                }
            }
        }

        // Resume in a loop rather than handing the user a failure to tap through.
        //
        // The camera closes a long transfer periodically — measured on a Nano reading its dock SD, a
        // 1.4 GB clip died at 438 MB, then at 921 MB, and finished on the third attempt, roughly every
        // ~10 s of streaming. Nothing is wrong: each resume Range-requests the remainder and picks up
        // exactly where it stopped.
        //
        // ⚠️ The retry must WAIT. Reconnecting immediately fails instantly — a 774 MB transfer was cut,
        // the retry 25 ms later moved zero bytes and threw the same "unexpected end of stream", and the
        // loop then read "moved no bytes" as a dead stall and gave up after one of its eight attempts.
        // Tapping Download again seconds later resumed and finished the file, which is the tell: the
        // camera needs a moment to let go of the previous transfer (and the socket it just closed must
        // not be reused — see HttpClient.download). So back off between attempts, and only treat
        // no-progress as terminal after [MAX_BARREN] of them in a row.
        //
        // ⚠️⚠️ DO NOT "optimise" this by failing fast on an HTTP 404 or 500. On this firmware **those
        // statuses are transient and mean "busy", not "gone"** — measured pulling one 1.14 GB file off a
        // Nano's dock SD, all for a URL that had already served the same file in full:
        //
        //     500 @0 MB → 404 @0 MB → 757 MB transferred → 404 → 404 → completed, 1143535883 bytes
        //
        // Treating either as fatal turns a file that downloads fine into a permanent failure. Only a run
        // of [MAX_BARREN] consecutive no-progress attempts is allowed to end the job.
        var attempt = 0
        var barren = 0                    // consecutive attempts that moved no bytes at all
        while (true) {
            checkInterrupted()
            val openingTracked = attempt == 0 && pending != null
            if (!changedPublication && (pending == null || (openingTracked && onOriginal != null))) {
                // A legacy filename match can suppress an ordinary copy, but cannot authorize
                // handing a different camera's bytes to Prepare.
                val existing = if (onOriginal == null) downloadedUri(context, f, camera)
                    else verifiedOriginal(context, source)
                existing?.let {
                    log("skip ${f.name} (already saved)")
                    onOriginal?.invoke(it)
                    return Result.Existing
                }
            }
            val uri = pending ?: run {
                val created = createPending(f, f.name) ?: return failed(FailureStage.GALLERY, IOException("Insert failed"))
                if (!prefs.edit().putString(key, created.toString()).putString("source_$created", source)
                        .remove(completedKey).remove(expectedKey).commit()) {
                    runCatching { context.contentResolver.delete(created, null, null) }
                    return failed(FailureStage.GALLERY, IOException("Cannot checkpoint pending item"))
                }
                pending = created
                created
            }
            val pfd = try {
                openPending(uri)
            } catch (e: Exception) {
                val result = failed(FailureStage.GALLERY, e)
                val reason = result.failure.reason
                if (!reason.endsJobImmediately && shouldDropResumeKey(reason, rowExists(uri))) {
                    prefs.edit { remove(key).remove(completedKey).remove(expectedKey) }
                    if (openingTracked) {
                        pending = null
                        continue
                    }
                }
                return result
            }
            val item: PendingDownload
            val outcome = try {
                if (openingTracked) {
                    val size = pfd.statSize
                    if (size > 0) log("resuming ${f.name} at ${size / 1_000_000} MB")
                }
                item = PendingDownload(
                    prefs.getLong(expectedKey, -1L), prefs.getLong(completedKey, -1L),
                    { prefs.edit { putLong(expectedKey, it) } },
                    {
                        if (!prefs.edit().putLong(completedKey, it).commit()) {
                            throw IOException("Cannot checkpoint complete body")
                        }
                    },
                )
                val fos = FileOutputStream(pfd.fileDescriptor)
                try {
                    item.transfer(fos, http, f.urlPath(), tick)
                } finally {
                    runCatching { fos.close() }
                }
            } catch (e: Exception) {
                return failed(FailureStage.SINK_WRITE, e)
            } finally {
                runCatching { pfd.close() } // Cleanup must not replace a transfer error.
            }

            checkInterrupted()
            if (item.publishIfComplete { markComplete(uri) }) {
                acknowledge(uri, item.after)
                if (onOriginal != null) {
                    // Use the exact published row, including provider-renamed photos.
                    if (item.after <= 0 || readableBytes(context, uri) != item.after) {
                        return failed(FailureStage.GALLERY, IOException("Cannot read published original $uri"))
                    }
                    onOriginal(uri)
                }
                return Result.Original
            }
            if (outcome.fetch == HttpClient.Fetch.RANGE_IGNORED) {
                log("camera ignored the resume range — restarting ${f.name} from 0")
            }
            val after = item.after
            val stage = if (outcome.sinkFailed) FailureStage.SINK_WRITE else FailureStage.FETCH
            val reason = classifyDownloadFailure(stage, outcome.cause, outcome.httpStatus)
            if (after > item.offset) barren = 0 else barren++
            if (reason.endsJobImmediately || barren >= MAX_BARREN || attempt >= MAX_RESUMES) {
                val detail = outcome.cause?.toString() ?: outcome.httpStatus?.let { "HTTP $it" } ?: outcome.fetch.name
                return Result.Failed(DownloadFailure(reason, detail))
            }
            attempt++
            val backoff = RESUME_BACKOFF_MS * barren.coerceAtLeast(1)
            // "dropped" vs "refused" matters when reading a log: a mid-stream cut is the camera pacing a
            // long read, whereas a refusal is it declining to start one. Both recover the same way.
            val what = when {
                outcome.sinkFailed -> "write failed"
                outcome.fetch == HttpClient.Fetch.INTERRUPTED -> "link dropped"
                else -> "camera refused"
            }
            log("$what at ${after / 1_000_000} MB — resuming ${f.name} in $backoff ms (attempt ${attempt + 1})")
            try {
                Thread.sleep(backoff)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return failed(FailureStage.OTHER, e)
            }
        }
    }

    // ---- trimmed download (MediaExtractor → MediaMuxer stream copy) ----------

    private fun downloadTrimmed(f: CameraFile, trim: TrimRange, tick: (Long) -> Unit): Result {
        if (!trim.isValid) return Result.Failed(DownloadFailure(DownloadFailureReason.UNSUPPORTED, "Invalid trim range"))
        val resolver = context.contentResolver
        val name = trimmedName(f, trim)
        val uri = createPending(context, f, name) ?: return failed(FailureStage.GALLERY, IOException("Insert failed"))
        var pfd: ParcelFileDescriptor? = null
        var extractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var saved = false
        try {
            try {
                pfd = openPending(uri)
            } catch (e: Exception) {
                return failed(FailureStage.GALLERY, e)
            }
            extractor = MediaExtractor()
            extractor.setDataSource(http.url(f.urlPath()))
            muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackMap = HashMap<Int, Int>()
            var video = -1
            var bufCap = 4 shl 20 // 4 MB floor — a 4K keyframe can be several MB
            for (t in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(t)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                if (video < 0 && mime.startsWith("video/")) video = t
                trackMap[t] = muxer.addTrack(fmt)
                if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                    bufCap = maxOf(bufCap, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                if (mime.startsWith("video/") && fmt.containsKey(MediaFormat.KEY_ROTATION))
                    muxer.setOrientationHint(fmt.getInteger(MediaFormat.KEY_ROTATION))
            }
            if (video < 0) return Result.Failed(DownloadFailure(DownloadFailureReason.UNSUPPORTED, "No video track"))

            val endUs = trim.endMs * 1000
            val startUs = extractor.selectAtVideoSync(video, trim.startMs * 1000) { it in trackMap } ?: 0L
            muxer.start()
            val buf = ByteBuffer.allocate(bufCap)
            val info = MediaCodec.BufferInfo()
            var written = 0L
            while (true) {
                val tIdx = extractor.sampleTrackIndex
                if (tIdx < 0) break
                val pts = extractor.sampleTime
                if (pts > endUs) break
                if (pts < startUs) { extractor.advance(); continue }
                val outTrack = trackMap.getValue(tIdx)
                val size = extractor.readSampleData(buf, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = pts - startUs
                info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                    MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(outTrack, buf, info)
                written += size
                tick(written)
                extractor.advance()
            }
            muxer.stop()
            checkInterrupted()
            try {
                // Commit before publication: after a crash IS_PENDING distinguishes an abandoned
                // muxer output (restart) from a completed export (never duplicate this batch).
                val receipt = trimKey(f.downloadSource(camera), trim)
                if (pfd.statSize <= 0 || !prefs.edit().putString(receipt, uri.toString()).commit()) {
                    throw IOException("Cannot checkpoint trimmed item")
                }
                checkInterrupted()
                markComplete(uri)
            } catch (e: Exception) {
                return failed(FailureStage.GALLERY, e)
            }
            saved = true
            log("trimmed ${f.name} → $name (${written / 1_000_000} MB of ${trim.durationMs} ms)")
            return Result.Trimmed
        } catch (e: Exception) {
            val reason = classifyTrimFailure(e) { http.headCode(f.urlPath()) > 0 }
            return Result.Failed(DownloadFailure(reason, e.toString()))
        } finally {
            runCatching { muxer?.release() } // A failed muxer may reject release.
            runCatching { extractor?.release() } // Preserve the original extractor error.
            runCatching { pfd?.close() } // Cleanup cannot change the export result.
            if (!saved) runCatching { resolver.delete(uri, null, null) } // Abandoned trims cannot resume.
        }
    }

    companion object {
        // Both transfer directions use the provider's final name and verified length, not manifest estimates.
        private fun android.content.SharedPreferences.Editor.rememberVideo(
            context: Context, file: CameraFile, uri: Uri, bytes: Long, log: ((String) -> Unit)? = null,
        ) {
            val column = MediaStore.MediaColumns.DISPLAY_NAME
            val name = try {
                context.contentResolver.query(uri, arrayOf(column), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            } catch (e: RuntimeException) {
                log?.invoke("Cannot read published name for $uri: $e")
                null
            }
            putString("saved_uri_${file.path}", uri.toString())
            putString("saved_name_${file.path}", name)
            putLong("saved_bytes_${file.path}", bytes)
        }

        private fun createPending(context: Context, f: CameraFile, displayName: String): Uri? {
            val (collection, relPath) = destination(f)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(f))
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            return context.contentResolver.insert(collection, values)
        }

        private fun markComplete(context: Context, uri: Uri) {
            val updated = context.contentResolver.update(
                uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null
            )
            if (updated == 0) throw IOException("Cannot publish $uri")
        }

        internal fun publishReceived(
            context: Context, file: CameraFile, source: InputStream, expected: Long, checkpoint: () -> Unit,
        ): Uri {
            require(expected > 0 && file.isVideo)
            val resolver = context.contentResolver
            val uri = createPending(context, file, file.name) ?: throw IOException("Insert failed")
            var published = false
            try {
                val target = resolver.openOutputStream(uri) ?: throw IOException("Cannot open pending recording")
                target.use { out ->
                    val buffer = ByteArray(256 * 1024)
                    var remaining = expected
                    while (remaining > 0) {
                        checkpoint()
                        val count = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (count < 0) throw IOException("Incomplete recording")
                        out.write(buffer, 0, count)
                        remaining -= count
                    }
                    if (source.read() != -1) throw IOException("Recording exceeds expected length")
                }
                if (readableBytes(context, uri) != expected) throw IOException("Stored length differs from original")
                checkpoint()
                markComplete(context, uri)
                published = true
                context.downloadPrefs.edit { rememberVideo(context, file, uri, expected) }
                return uri
            } finally {
                if (!published) resolver.delete(uri, null, null)
            }
        }
        /**
         * Total attempts allowed per whole-file job, productive or not — a runaway guard, not a budget.
         *
         * Deliberately generous, because [MAX_BARREN] is what actually ends a hopeless transfer and an
         * attempt costs under a second. Measured: a **1.14 GB file off a Nano's dock SD took six
         * attempts** — one genuine mid-stream cut plus four refusals around it. Eight would not have
         * covered a file twice that size.
         */
        private const val MAX_RESUMES = 20

        /**
         * Consecutive zero-byte attempts before the transfer is called stalled. This is the real limit:
         * progress resets it, so only a transfer that has genuinely stopped moving trips it.
         *
         * Must be well above 1. The camera routinely refuses two or three reconnects in a row before
         * serving again — with a limit of 1, a file 66 % downloaded was abandoned outright, and the user
         * tapping Download again completed it.
         */
        private const val MAX_BARREN = 5

        /** Pause before a resume, multiplied by the barren-attempt count (0.75 s, 1.5 s, 2.25 s, …). */
        private const val RESUME_BACKOFF_MS = 750L

        private fun destination(file: CameraFile) = when {
            file.isVideo -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/Open Action"
            file.isImage -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/Open Action"
            else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "Download/Open Action"
        }

        private fun readableBytes(context: Context, uri: Uri): Long? = try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        } catch (_: IOException) {
            null // Deleted between query and open; try another sibling.
        } catch (_: SecurityException) {
            null
        }

        internal fun trimKey(source: String, trim: TrimRange) = "trim_${trim.startMs}:${trim.endMs}:$source"

        private fun isPending(context: Context, uri: Uri): Boolean? {
            val cursor = context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)
                ?: throw IOException("Cannot verify publication")
            return cursor.use { if (it.moveToFirst()) it.getInt(0) != 0 else null }
        }

        private fun publication(context: Context, uri: Uri, bytes: Long): ResumeRow {
            val pending = isPending(context, uri)
            return resumeRow(pending, bytes, if (pending == false) readableBytes(context, uri) else null)
        }

        internal fun publishedTrim(context: Context, key: String): Boolean =
            publishedTrim(context.downloadPrefs.getString(key, null)) { isPending(context, it.toUri()) }

        // A trim is only a completion receipt, never an input to Prepare or an append. Edits to
        // the published file must not cause a duplicate export or block the rest of the queue.
        internal fun publishedTrim(receipt: String?, pending: (String) -> Boolean?): Boolean =
            receipt != null && pending(receipt) == false

        /** Unlike the gallery's legacy lookup, recovery requires the exact source and HTTP byte count. */
        internal fun verifiedOriginal(context: Context, source: String): Uri? {
            val prefs = context.downloadPrefs
            return verifiedOriginal(source, { prefs.getString(it, null) }, { prefs.getLong(it, -1L) }) { uri, bytes ->
                publication(context, uri.toUri(), bytes)
            }?.toUri()
        }

        internal fun verifiedOriginal(
            source: String,
            string: (String) -> String?,
            length: (String) -> Long,
            probe: (String, Long) -> ResumeRow,
        ): String? {
            fun verify(uriKey: String, bytesKey: String): String? {
                val raw = string(uriKey) ?: return null
                if (string("source_$raw") != source) return null
                val bytes = length(bytesKey)
                return raw.takeIf { bytes > 0 && probe(it, bytes) == ResumeRow.PUBLISHED }
            }
            return verify("saved_uri_$source", "saved_bytes_$source")
                ?: verify("dl_$source", "dl_complete_$source")
        }

        /** The same readable, published copy for download suppression and Share/Edit. */
        fun downloadedUri(context: Context, file: CameraFile, camera: String): Uri? {
            val (collection, folder) = destination(file)
            val resolver = context.contentResolver
            val video = file.isVideo
            val prefs = context.downloadPrefs
            val source = file.downloadSource(camera)
            val record = if (prefs.contains("saved_uri_$source")) source else file.path
            val saved = prefs.getString("saved_uri_$record", null)?.toUri()
            val savedId = saved?.lastPathSegment?.toLongOrNull()
            val published = if (savedId != null) {
                PublishedVideo(savedId, prefs.getString("saved_name_$record", null),
                    prefs.getLong("saved_bytes_$record", 0L))
            } else null
            val name = file.name
            val download = SavedDownload(name, folder, video, file.sizeBytes, published)
            val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.IS_PENDING)
            // LIKE only narrows the cursor; underscores and percent signs in names are not
            // literal in SQL patterns. Validate the entire name and folder before opening a row.
            val args = ArrayList<String>(7).apply {
                addAll(download.folders)
                add(name)
            }
            val selection = buildString {
                append("${MediaStore.MediaColumns.RELATIVE_PATH} IN (?,?,?,?) AND (")
                append("${MediaStore.MediaColumns.DISPLAY_NAME}=?")
                if (video) {
                    append(" OR ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
                    args.add("${name.substringBeforeLast('.')} (%)%")
                }
                if (savedId != null) {
                    append(" OR ${MediaStore.MediaColumns._ID}=?")
                    args.add(savedId.toString())
                }
                append(")")
            }
            return try {
                resolver.query(collection, columns, selection, args.toTypedArray(), null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val uri = if (saved != null && id == savedId) saved else ContentUris.withAppendedId(collection, id)
                        val owner = prefs.getString("source_$uri", null)
                        if (owner != null && owner != source) continue
                        val matches = download.matches(id, c.getString(1), c.getString(2), c.getInt(3) != 0) {
                            readableBytes(context, uri)
                        }
                        if (matches) return uri
                    }
                    null
                }
            } catch (_: SecurityException) {
                null
            }
        }

        /** MIME for a saved copy, matching what the download wrote. */
        fun mimeOf(file: CameraFile): String = when {
            file.isVideo -> "video/mp4"
            file.isImage -> if (file.ext == "DNG") "image/x-adobe-dng" else "image/jpeg"
            file.ext == "WAV" -> "audio/x-wav"
            else -> "application/octet-stream"
        }
    }
}
