package io.longday.openaction.export

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import io.longday.openaction.R
import io.longday.openaction.core.FileLog
import io.longday.openaction.export.ExportState.Failure
import io.longday.openaction.export.ExportState.Phase
import io.longday.openaction.net.FolderOutput
import io.longday.openaction.net.SizedDelivery
import io.longday.openaction.ui.ExportActivity
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs one scenario: list, the owner's choice, transfer, then processing without the camera. */
internal class ExportService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val store by lazy { ExportStore(this) }
    private val wake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenAction:export")
            .apply { setReferenceCounted(false) }
    }
    private var work: Job? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.export_title), NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(ID, notification(state.value.describe(this)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (intent?.action == STOP) stopWork()
        else if (work == null) {
            val request = handoff
            handoff = null
            work = scope.launch {
                val updates = launch {
                    state.map { it.describe(this@ExportService) }.distinctUntilChanged().collect {
                        manager.notify(ID, notification(it))
                        // A name changes at once, a percentage does not need more.
                        delay(NOTIFY_MS)
                    }
                }
                try {
                    if (request != null) transfer(request.first, request.second)
                    process()
                } finally {
                    updates.cancel()
                    finish()
                }
            }
        }
        // Transfer needs the owner and the camera. Unfinished processing goes on when the app opens.
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, ExportActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.export_title)).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(0, getString(R.string.export_stop), stop).build()
    }

    private fun stopWork() {
        val job = work ?: return finish()
        if (state.value.phase != Phase.OFF) current.update { it.copy(phase = Phase.STOPPING) }
        // The owner's decision, unlike Android stopping the app.
        store.processing = false
        job.cancel()
    }

    private fun finish() {
        if (wake.isHeld) wake.release()
        work = null
        current.update { it.copy(phase = Phase.OFF, plan = null, file = null) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        handoff?.second?.close()
        handoff = null
        super.onDestroy()
    }

    private suspend fun transfer(scenario: Scenario, source: ExportSource) {
        try {
            withContext(Dispatchers.IO) { move(scenario, source) }
        } catch (e: IOException) {
            fail(if (e is StorageFailure) Failure.STORAGE else Failure.CONNECTION, e)
        } finally {
            source.close()
            store.transferring = false
        }
    }

    private fun fail(failure: Failure, cause: IOException) {
        FileLog.warning("Export stopped: ${cause.javaClass.simpleName}, ${cause.cause?.javaClass?.simpleName}")
        current.update { it.copy(failure = failure) }
    }

    private suspend fun move(scenario: Scenario, source: ExportSource) {
        val context = coroutineContext
        val checkpoint = { context.ensureActive() }
        wake.acquire(WAKE_MS)
        val listing = source.list(checkpoint)
        val fresh = listing.clips.filter { clip ->
            checkpoint()
            !store.records.contains(clip) { offset, size -> source.read(clip, offset, size) }
        }.sortedWith(Clip.oldestFirst)
        FileLog.warning("Export: ${listing.clips.size} originals, ${fresh.size} new, ${listing.unreadable} without a size")
        val empty = listing.clips.isEmpty() && listing.unreadable == 0
        current.update { it.copy(unreadable = listing.unreadable, empty = empty, nothingNew = fresh.isEmpty() && !empty) }
        if (fresh.isEmpty()) return

        val limit = StorageLimit(noBackupFilesDir.totalSpace, scenario.limitPercent)
        fun room() = limit.room(noBackupFilesDir.usableSpace)
        val partial = fresh.mapNotNull { clip ->
            store.partial(clip)?.let { PhoneFile.size(contentResolver, it) }?.let { clip.location to it }
        }.toMap()
        val plan = ExportPlan(fresh, partial, room(), scenario::reserve)
        val answer = CompletableDeferred<Set<String>>()
        choice = answer
        current.update { it.copy(phase = Phase.PLANNED, plan = plan, left = fresh.size) }
        if (wake.isHeld) wake.release()
        val chosen = answer.await().let { picked -> fresh.filter { it.location in picked } }
        current.update {
            it.copy(phase = Phase.TRANSFER, plan = null, count = chosen.size, totalBytes = chosen.sumOf { clip -> clip.bytes })
        }

        store.transferring = true
        var reserve = 0L
        var before = 0L
        val pace = TransferPace(SystemClock::elapsedRealtime)
        fun fits(bytes: Long) = room() >= bytes + reserve
        val mover = ClipMove(source, checkpoint, { delay(it) }, awaitRoom = { bytes ->
            wake.acquire(WAKE_MS)
            if (!fits(bytes)) {
                current.update { it.copy(phase = Phase.LIMIT) }
                pace.pause {
                    while (!fits(bytes)) {
                        wake.acquire(WAKE_MS)
                        delay(LIMIT_MS)
                    }
                }
                current.update { it.copy(phase = Phase.TRANSFER) }
            }
        }, ::fits)
        for ((index, clip) in chosen.withIndex()) {
            reserve = maxOf(reserve, scenario.reserve(clip))
            val process = scenario.processes(clip)
            pace.skip(partial[clip.location] ?: 0)
            current.update { it.copy(file = clip.name, index = index + 1, doneBytes = before) }
            try {
                val deleted = PhoneFile.open(contentResolver, clip, store.partial(clip), process,
                    created = { store.begin(clip, it) },
                    record = { uri, digest -> store.finish(clip, uri, digest, scenario.id.takeIf { process }) },
                ).use { file ->
                    var shown = 0L
                    mover.run(clip, file, scenario.delete) { bytes ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - shown >= PROGRESS_MS) {
                            shown = now
                            wake.acquire(WAKE_MS)
                            val done = before + bytes
                            current.update { it.copy(doneBytes = done, leftMs = pace.leftMs(done, it.totalBytes)) }
                        }
                    }
                }
                current.update {
                    it.copy(moved = it.moved + 1, left = it.left - 1, kept = it.kept + if (scenario.delete && !deleted) 1 else 0)
                }
            } catch (e: IOException) {
                if (e is SourceLost || e is StorageFailure) throw e
                FileLog.warning("Cannot verify a copy: ${e.message}")
                current.update { it.copy(damaged = it.damaged + 1) }
            }
            before += clip.bytes
        }
        FileLog.warning("Export: moved ${state.value.moved} of ${chosen.size}, ${before / 1_000_000} MB in ${pace.spentMs / 1000} s")
    }

    private suspend fun process() = withContext(Dispatchers.IO) {
        for (uri in store.unfinished) SizedDelivery.discard(contentResolver, uri.toUri())
        store.unfinished = emptySet()
        val parts = File(noBackupFilesDir, "export-parts").apply { mkdirs() }
        parts.listFiles()?.forEach { it.delete() }
        val queue = store.queue()
        if (queue.isNotEmpty()) {
            store.processing = true
            current.update { it.copy(phase = Phase.PROCESSING, count = queue.size, doneBytes = 0, totalBytes = 0) }
            for ((index, item) in queue.withIndex()) {
                current.update { it.copy(index = index + 1) }
                process(item.first, store.scenario(item.second), parts)
            }
        }
        store.processing = false
    }

    private suspend fun process(uri: Uri, scenario: Scenario?, parts: File) {
        val context = coroutineContext
        val name = PhoneFile.name(contentResolver, uri)
        // The owner removed the original or the scenario.
        if (name == null || scenario == null) return store.processed(uri)
        val output = scenario.folder?.let { FolderOutput(contentResolver, it.toUri()) } ?: GalleryOutput(contentResolver)
        wake.acquire(WAKE_MS)
        current.update { it.copy(file = name) }
        try {
            val result = SizedDelivery.deliver(contentResolver, uri, name, name.endsWith(".mp4", ignoreCase = true), output, parts,
                scenario.gps, scenario.partBytes, { store.unfinished += it.toString() }) {
                context.ensureActive()
                wake.acquire(WAKE_MS)
            }
            // The results are complete from here on, even if the original cannot be removed.
            store.unfinished = emptySet()
            store.processed(uri)
            if (contentResolver.delete(uri, null, null) == 0) FileLog.warning("Cannot delete a processed original")
            current.update { it.copy(processed = it.processed + 1, withoutLocation = it.withoutLocation + if (result.withoutLocation > 0) 1 else 0) }
            FileLog.warning("Processed a file into ${result.parts} part(s), ${result.withoutLocation} without location")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Media codecs and storage providers fail with many unchecked types. The original stays queued.
            FileLog.warning("Cannot process a file: ${e.javaClass.simpleName}")
            store.unfinished = emptySet()
            current.update { it.copy(unprocessed = it.unprocessed + 1) }
        }
    }

    companion object {
        private const val CHANNEL = "camera_export"
        private const val ID = 43
        private const val STOP = "io.longday.openaction.STOP_EXPORT"
        private const val WAKE_MS = 10 * 60_000L
        private const val LIMIT_MS = 3000L
        private const val PROGRESS_MS = 500L
        private const val NOTIFY_MS = 1000L

        private val current = MutableStateFlow(ExportState())
        val state: StateFlow<ExportState> = current
        private var handoff: Pair<Scenario, ExportSource>? = null
        @Volatile private var choice: CompletableDeferred<Set<String>>? = null

        val active get() = current.value.phase != Phase.OFF

        /** Processing leaves the camera free for Files and Remote. */
        val holdsCamera get() = current.value.phase !in setOf(Phase.OFF, Phase.PROCESSING)

        /** Takes over [source] and closes it on the main thread. */
        fun start(context: Context, scenario: Scenario, source: ExportSource) {
            check(!active)
            handoff = scenario to source
            begin(context, ExportState(Phase.READING))
        }

        /** Processes originals that an earlier run left in the inbox. */
        fun process(context: Context) {
            if (!active) begin(context, ExportState(Phase.PROCESSING))
        }

        /** Continues after Android stopped the app. True when a transfer was cut and the owner has to know. */
        fun resume(context: Context): Boolean {
            if (active) return false
            val store = ExportStore(context)
            if (!store.transferring) {
                if (store.processing) process(context)
                return false
            }
            store.transferring = false
            begin(context, ExportState(Phase.PROCESSING, failure = Failure.CONNECTION))
            return true
        }

        private fun begin(context: Context, state: ExportState) {
            current.value = state
            context.startForegroundService(Intent(context, ExportService::class.java))
        }

        /** Locations of the clips the owner picked from the plan. */
        fun confirm(locations: Set<String>) {
            choice?.complete(locations)
        }

        fun stop(context: Context) {
            if (active) context.startForegroundService(Intent(context, ExportService::class.java).setAction(STOP))
        }
    }
}
