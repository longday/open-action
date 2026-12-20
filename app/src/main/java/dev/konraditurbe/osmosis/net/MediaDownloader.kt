package dev.konraditurbe.osmosis.net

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
import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.core.TrimRange
import dev.konraditurbe.osmosis.core.urlPath
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Downloads camera files into shared media collections (Movies/Pictures/Download → /Osmosis).
 *
 * Whole files stream to a pending MediaStore item with progress + resume (interrupted items reopen,
 * seek to their current length, and Range-request the remainder). Trimmed jobs instead re-mux a time
 * window off the full-res clip with MediaExtractor → MediaMuxer: a keyframe-aligned stream copy (no
 * re-encode) that, because MediaExtractor range-fetches, pulls only the window's bytes off the camera.
 */
class MediaDownloader(
    private val context: Context,
    private val http: HttpClient,
    private val log: (String) -> Unit,
) {
    /** One queued download: a whole file, or a trimmed time window of it. */
    data class Job(val file: CameraFile, val trim: TrimRange? = null)

    interface Progress {
        fun onStart(totalFiles: Int, totalBytes: Long)
        fun onFileStart(index: Int, name: String, fileBytes: Long)
        fun onTick(fileDone: Long, overallDone: Long)
        /** One job finished. [done] is true when it's now on the device (saved OR already-present/skipped) —
         *  i.e. safe to drop from the queue; false only when it failed/paused and should be retried. */
        fun onFileDone(index: Int, done: Boolean, failure: DownloadFailure?)
        fun onComplete(saved: Int, skipped: Int, failed: Int)
    }

    private sealed interface Result {
        object Saved : Result
        object Skipped : Result
        class Failed(val failure: DownloadFailure) : Result
    }

    private fun failed(stage: FailureStage, e: Throwable): Result.Failed {
        val reason = classifyDownloadFailure(stage, e)
        return Result.Failed(DownloadFailure(reason, e.toString()))
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
    }

    private val prefs get() = context.getSharedPreferences("osmosis_dl", Context.MODE_PRIVATE)

    fun run(jobs: List<Job>, p: Progress) {
        val sizes = jobs.map { estimateBytes(it) }
        p.onStart(jobs.size, sizes.sum())
        var overallBase = 0L
        var saved = 0; var skipped = 0; var failed = 0
        for ((i, job) in jobs.withIndex()) {
            val sz = sizes[i]
            p.onFileStart(i, displayName(job), sz)
            val tick = { done: Long ->
                checkInterrupted()
                p.onTick(done, overallBase + done)
            }
            val r = try {
                checkInterrupted()
                if (job.trim != null) downloadTrimmed(job.file, job.trim, tick)
                else downloadOne(job.file, tick)
            } catch (e: Exception) {
                failed(FailureStage.OTHER, e)
            }
            when (r) {
                Result.Saved -> saved++
                Result.Skipped -> skipped++
                is Result.Failed -> failed++
            }
            val failure = (r as? Result.Failed)?.failure
            p.onFileDone(i, failure == null, failure)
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

    private fun downloadOne(f: CameraFile, tick: (Long) -> Unit): Result {
        val key = "dl_" + f.path
        // Manifest size is an estimate. Only a complete HTTP body can authorize publication.
        val completedKey = "dl_complete_" + f.path
        // Ignore malformed legacy preferences; there is no usable item to reopen.
        var pending = prefs.getString(key, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }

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
            val openingTracked = attempt == 0 && pending != null
            val uri = pending ?: run {
                if (isAlreadyDownloaded(f)) { log("skip ${f.name} (already saved)"); return Result.Skipped }
                val created = createPending(f, f.name) ?: return failed(FailureStage.GALLERY, IOException("Insert failed"))
                prefs.edit().putString(key, created.toString()).remove(completedKey).apply()
                pending = created
                created
            }
            val pfd = try {
                openPending(uri)
            } catch (e: Exception) {
                val result = failed(FailureStage.GALLERY, e)
                val reason = result.failure.reason
                if (!reason.endsJobImmediately && shouldDropResumeKey(reason, rowExists(uri))) {
                    prefs.edit().remove(key).remove(completedKey).apply()
                    if (openingTracked) {
                        pending = null
                        continue
                    }
                }
                return result
            }
            val offset: Long
            val outcome: HttpClient.FetchResult?
            val after: Long
            try {
                offset = pfd.statSize.coerceAtLeast(0L)
                val completedLength = if (openingTracked) prefs.getLong(completedKey, -1L) else -1L
                if (completedLength == offset) {
                    outcome = null // Only publication remains after an earlier complete transfer.
                    after = offset
                } else {
                    if (completedLength >= 0) prefs.edit().remove(completedKey).apply()
                    if (attempt == 0 && offset > 0) log("resuming ${f.name} at ${offset / 1_000_000} MB")
                    val fos = FileOutputStream(pfd.fileDescriptor)
                    try {
                        fos.channel.position(offset)
                        outcome = http.downloadDetailed(f.urlPath(), fos, offset, tick)
                        if (outcome.fetch == HttpClient.Fetch.RANGE_IGNORED) {
                            // Appending a whole response at the old offset would corrupt the file.
                            fos.channel.truncate(0L)
                            log("camera ignored the resume range — restarting ${f.name} from 0")
                        }
                    } finally {
                        runCatching { fos.close() } // Download flushed the sink; statSize governs resume.
                    }
                    after = pfd.statSize.coerceAtLeast(0L)
                }
            } catch (e: Exception) {
                return failed(FailureStage.SINK_WRITE, e)
            } finally {
                runCatching { pfd.close() } // Cleanup must not replace a transfer error.
            }

            if (outcome == null || outcome.fetch == HttpClient.Fetch.DONE) {
                // If publication fails, retry it without requesting a range past EOF.
                if (outcome != null) prefs.edit().putLong(completedKey, after).apply()
                checkInterrupted()
                markComplete(uri)
                prefs.edit().remove(key).remove(completedKey).apply()
                return Result.Saved
            }
            checkInterrupted()
            val stage = if (outcome.sinkFailed) FailureStage.SINK_WRITE else FailureStage.FETCH
            val reason = classifyDownloadFailure(stage, outcome.cause, outcome.httpStatus)
            if (after > offset) barren = 0 else barren++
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
        val uri = createPending(f, name) ?: return failed(FailureStage.GALLERY, IOException("Insert failed"))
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
            var bufCap = 4 shl 20 // 4 MB floor — a 4K keyframe can be several MB
            for (t in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(t)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                extractor.selectTrack(t)
                trackMap[t] = muxer.addTrack(fmt)
                if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                    bufCap = maxOf(bufCap, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                if (mime.startsWith("video/") && fmt.containsKey(MediaFormat.KEY_ROTATION))
                    muxer.setOrientationHint(fmt.getInteger(MediaFormat.KEY_ROTATION))
            }
            if (trackMap.isEmpty()) return Result.Failed(DownloadFailure(DownloadFailureReason.UNSUPPORTED, "No A/V tracks"))

            val endUs = trim.endMs * 1000
            muxer.start()
            extractor.seekTo(trim.startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buf = ByteBuffer.allocate(bufCap)
            val info = MediaCodec.BufferInfo()
            var firstPts = -1L
            var written = 0L
            while (true) {
                val tIdx = extractor.sampleTrackIndex
                if (tIdx < 0) break
                val pts = extractor.sampleTime
                if (pts > endUs) break
                val outTrack = trackMap[tIdx]
                if (outTrack == null) { extractor.advance(); continue }
                val size = extractor.readSampleData(buf, 0)
                if (size < 0) break
                if (firstPts < 0) firstPts = pts
                info.offset = 0
                info.size = size
                info.presentationTimeUs = (pts - firstPts).coerceAtLeast(0)
                info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                    MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(outTrack, buf, info)
                written += size
                tick(written)
                extractor.advance()
            }
            muxer.stop()
            try {
                markComplete(uri)
            } catch (e: Exception) {
                return failed(FailureStage.GALLERY, e)
            }
            saved = true
            log("trimmed ${f.name} → $name (${written / 1_000_000} MB of ${trim.durationMs} ms)")
            return Result.Saved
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

    // ---- MediaStore plumbing ------------------------------------------------

    // Collection + folder are keyed on isVideo/isImage (a DNG raw counts as an image, so it lands in
    // Pictures next to its JPEG); only the MIME is refined per extension so a raw or an audio-backup
    // sidecar is stored as what it actually is. downloadedUri mirrors the collection/folder choice.
    private fun collectionFor(f: CameraFile): Triple<Uri, String, String> = when {
        f.isVideo -> Triple(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Osmosis", "video/mp4")
        f.isImage -> Triple(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures/Osmosis",
            if (f.ext == "DNG") "image/x-adobe-dng" else "image/jpeg")
        else -> Triple(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/Osmosis",
            if (f.ext == "WAV") "audio/x-wav" else "application/octet-stream")
    }

    private fun createPending(f: CameraFile, displayName: String): Uri? {
        val (collection, relPath, mime) = collectionFor(f)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return context.contentResolver.insert(collection, values)
    }

    private fun markComplete(uri: Uri) {
        val updated = context.contentResolver.update(
            uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null
        )
        if (updated == 0) throw IOException("Cannot publish $uri")
    }

    companion object {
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

        /**
         * True if [file] is already fully saved **in its Osmosis folder**. Matched by display name,
         * relative path and **completed** state (`IS_PENDING=0`) — NOT by exact byte size. A completed
         * row is only ever written after a full transfer, so name + folder is sufficient proof. (An
         * exact-size match false-negatived files whose manifest size disagreed slightly with the stored
         * bytes, re-saving them as duplicates every run.)
         *
         * The relative-path clause matters: this used to match on name alone, across the whole
         * MediaStore, on the assumption that a capture name is globally unique. A camera name
         * (`DJI_20260329115359_0211_D.MP4`) very nearly is — but a **drone**'s DCF name is just
         * `DJI_0554.JPG`, one of the most common filenames there is, so any unrelated DJI photo already
         * on the device made us declare the file downloaded and gray out the button for something never
         * saved. Scoping the query to the folder we write to costs nothing and can't be wrong.
         */
        fun isDownloaded(context: Context, file: CameraFile): Boolean = downloadedUri(context, file) != null

        /**
         * The saved copy's `content://` Uri, or null if it isn't in the gallery yet.
         *
         * The match [isDownloaded] documents — completed row, matched on name **and** our own relative
         * path — but keeping the row id instead of discarding it, so the file can be handed to another
         * app (share / edit). A MediaStore Uri is directly grantable, which a raw path would not be.
         */
        fun downloadedUri(context: Context, file: CameraFile): Uri? {
            val collection = when {
                file.isVideo -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                file.isImage -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
            }
            // Must agree with createPending's RELATIVE_PATH, or nothing we save is ever found again.
            val relPath = when {
                file.isVideo -> "Movies/Osmosis"
                file.isImage -> "Pictures/Osmosis"
                else -> "Download/Osmosis"
            }
            val proj = arrayOf(MediaStore.MediaColumns._ID)
            val sel = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.IS_PENDING}=0" +
                " AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
            return runCatching {
                context.contentResolver
                    .query(collection, proj, sel, arrayOf(file.name, "$relPath%"), null)
                    ?.use { c ->
                        if (c.moveToFirst()) ContentUris.withAppendedId(collection, c.getLong(0)) else null
                    }
            }.getOrNull()
        }

        /** MIME for a saved copy, matching what the download wrote (see [collectionFor]). */
        fun mimeOf(file: CameraFile): String = when {
            file.isVideo -> "video/mp4"
            file.isImage -> if (file.ext == "DNG") "image/x-adobe-dng" else "image/jpeg"
            file.ext == "WAV" -> "audio/x-wav"
            else -> "application/octet-stream"
        }
    }

    /** See [isDownloaded]: a completed row with our unique capture-name = already saved (no size match). */
    private fun isAlreadyDownloaded(f: CameraFile): Boolean = isDownloaded(context, f)
}
