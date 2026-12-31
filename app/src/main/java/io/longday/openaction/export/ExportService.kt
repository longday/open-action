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
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import io.longday.openaction.R
import io.longday.openaction.core.FileLog
import io.longday.openaction.core.LaunchReconnect
import io.longday.openaction.export.ExportState.Failure
import io.longday.openaction.export.ExportState.Phase
import io.longday.openaction.export.FileProgress.Place
import io.longday.openaction.export.FileProgress.Stage
import io.longday.openaction.net.DjiLocationCopy
import io.longday.openaction.net.FolderOutput
import io.longday.openaction.net.GpsGaps
import io.longday.openaction.net.SizedDelivery
import io.longday.openaction.net.VideoCut
import io.longday.openaction.rsdk.GpsCadence
import io.longday.openaction.rsdk.GpsService
import io.longday.openaction.rsdk.RemoteCameraTarget
import io.longday.openaction.ui.ExportActivity
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs one scenario: list, the owner's choice, then transfer. Each moved original is processed while the next one is copied. */
internal class ExportService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val store by lazy { ExportStore(this) }
    private val parts by lazy { File(noBackupFilesDir, "export-parts") }
    private val wake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenAction:export")
            .apply { setReferenceCounted(false) }
    }
    @Volatile private var awakeMs = 0L
    private var work: Job? = null
    private var lastStart = 0
    private var stopped = false
    @Volatile private var transferred = false
    private lateinit var processing: ProcessingQueue<Pair<Uri, String>>
    private lateinit var gaps: GpsGaps
    /** Videos not processed yet. */
    private val prepared = HashMap<Uri, Prepared>()

    /** [track] is null when the video has no telemetry or its gaps are not filled. */
    private class Prepared(val cuts: List<VideoCut.Trim>, val track: DjiLocationCopy.Track?)

    /** What Remote needs to connect without the main screen. */
    class Remote(val camera: RemoteCameraTarget, val cadence: GpsCadence)

    private class Handoff(val scenario: Scenario, val source: ExportSource, val remote: Remote?)

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.export_title), NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(ID, notification(state.value.describe(this)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (intent?.action == STOP) stopWork()
        else if (work == null) {
            val request = handoff
            handoff = null
            // Android can reuse this service for the next run.
            stopped = false
            transferred = false
            processing = ProcessingQueue(store::queue, ::process)
            work = scope.launch {
                val updates = launch {
                    state.map { it.describe(this@ExportService) }.distinctUntilChanged().collect {
                        manager.notify(ID, notification(it))
                        // A name changes at once, a percentage does not need more.
                        delay(NOTIFY_MS)
                    }
                }
                val history = launch(Dispatchers.IO) {
                    state.distinctUntilChangedBy { it.files.map { file -> file.stage } }.collect { store.history.save(it, null) }
                }
                try {
                    // Also after a stop, the run ends only when neither part touches files any more.
                    coroutineScope {
                        launch(Dispatchers.IO) { processAll() }
                        if (request != null) transfer(request)
                        transferred = true
                        current.update { if (it.processing != null) it.copy(phase = Phase.PROCESSING) else it }
                        processing.close()
                    }
                } finally {
                    updates.cancel()
                    withContext(NonCancellable) {
                        history.cancelAndJoin()
                        withContext(Dispatchers.IO) { store.history.save(state.value, System.currentTimeMillis()) }
                    }
                    // The owner's decision, unlike Android stopping the app.
                    if (stopped) store.processing = false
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

    /** Keeps the phone awake for [WAKE_MS] more. Called for every sample, so it asks Android only once in a while. */
    private fun stayAwake() {
        val now = SystemClock.elapsedRealtime()
        if (wake.isHeld && now - awakeMs < WAKE_RENEW_MS) return
        awakeMs = now
        wake.acquire(WAKE_MS)
    }

    private fun stopWork() {
        val job = work ?: return finish()
        if (state.value.phase != Phase.OFF) current.update { it.copy(phase = Phase.STOPPING, stopped = true) }
        stopped = true
        job.cancel()
    }

    private fun finish() {
        if (wake.isHeld) wake.release()
        work = null
        current.update { it.copy(phase = Phase.OFF, plan = null, file = null, processing = null, speed = null, files = emptyList()) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        // A start that is already on its way keeps the service.
        stopSelf(lastStart)
    }

    override fun onDestroy() {
        scope.cancel()
        handoff?.source?.close()
        handoff = null
        super.onDestroy()
    }

    private suspend fun transfer(request: Handoff) {
        val source = request.source
        try {
            coroutineScope {
                val moving = async(Dispatchers.IO) { move(request.scenario, source) }
                val watching = launch {
                    source.recording()
                    // Remote goes first: the new recording has no location until it connects.
                    val connecting = request.remote?.let { GpsService.start(this@ExportService, it.camera, it.cadence) }
                    FileLog.warning("Export postponed: the camera records, Remote started: $connecting")
                    fail(Failure.RECORDING)
                    current.update { it.copy(phase = Phase.STOPPING, plan = null) }
                    moving.cancel()
                }
                moving.join()
                watching.cancel()
            }
        } catch (e: IOException) {
            FileLog.warning("Export stopped: ${e.javaClass.simpleName}, ${e.cause?.javaClass?.simpleName}")
            fail(if (e is StorageFailure) Failure.STORAGE else Failure.CONNECTION)
            // The camera may have closed its Wi-Fi to record.
            val remote = request.remote?.takeIf { it.camera.address in LaunchReconnect.enabled(this) }
            if (e is SourceLost && remote != null) GpsService.startOnLaunch(this, listOf(remote.camera), remote.cadence)
        } finally {
            source.close()
            if (request.remote != null) GpsService.endStandby(this)
            store.transferring = false
        }
    }

    private fun fail(failure: Failure) {
        current.update {
            it.copy(failure = failure, files = it.files.map { file ->
                if (file.stage == Stage.WAITING || file.stage == Stage.MOVING) file.copy(stage = Stage.LEFT) else file
            })
        }
    }

    private suspend fun move(scenario: Scenario, source: ExportSource) {
        val context = coroutineContext
        val checkpoint = { context.ensureActive() }
        stayAwake()
        val listing = source.list(scenario.needsPreviews, { checked, all -> current.update { it.copy(checked = checked, toCheck = all) } }, checkpoint)
        val clips = listing.clips.filter(scenario::copies).sortedWith(Clip.oldestFirst)
        val (known, fresh) = clips.partition { clip ->
            checkpoint()
            store.records.contains(clip) { offset, size -> source.read(clip, offset, size) }
        }
        FileLog.warning("Export: ${clips.size} files, ${fresh.size} new, ${listing.unreadable} without a size" +
            if (listing.complete) "" else ", list incomplete")
        val empty = listing.clips.isEmpty() && listing.unreadable == 0 && listing.complete
        current.update {
            it.copy(listed = clips.size, fresh = fresh.size, unreadable = listing.unreadable, incomplete = !listing.complete, empty = empty,
                nothingNew = fresh.isEmpty() && !empty && listing.complete)
        }
        if (clips.isEmpty()) return
        val times = store.history.exported()
        val exported = known.associate { it.location to times[ExportHistory.key(it.path, it.bytes)] }

        val limit = StorageLimit(noBackupFilesDir.totalSpace, scenario.limitPercent)
        fun room() = limit.room(noBackupFilesDir.usableSpace)
        val partial = clips.mapNotNull { clip ->
            store.partial(clip)?.let { PhoneFile.size(contentResolver, it) }?.let { clip.location to it }
        }.toMap()
        val previews = clips.filter { it.previewOf != null }.associateBy { it.previewOf }
        // The results of its preview, and one cut part of it, appear together with those of the original.
        fun reserve(clip: Clip) = scenario.reserve(clip) +
            if (scenario.processes(clip)) 2 * (previews[clip.location]?.bytes ?: 0) else 0
        val plan = ExportPlan(clips, partial, room(), ::reserve, exported)
        val answer = CompletableDeferred<Set<String>>()
        choice = answer
        current.update { it.copy(phase = Phase.PLANNED, plan = plan, left = fresh.size) }
        if (wake.isHeld) wake.release()
        val chosen = answer.await().let { picked -> clips.filter { it.location in picked } }
        val originals = chosen.filter { it.previewOf == null }.associateBy { it.location }
        // A preview is cut like its original, even if it is small itself.
        fun processes(clip: Clip) = scenario.processes(originals[clip.previewOf] ?: clip)
        val copiedPreviews = HashSet<String>()
        current.update {
            it.copy(phase = Phase.TRANSFER, plan = null, nothingNew = false, startedMs = System.currentTimeMillis(), count = chosen.size, totalBytes = chosen.sumOf { clip -> clip.bytes },
                files = it.files + chosen.map { clip -> FileProgress(clip.location, clip.name, clip.bytes, processes = processes(clip), path = clip.path, preview = clip.previewOf != null) })
        }

        store.transferring = true
        processing.arrived()
        var reserve = 0L
        var before = 0L
        val pace = TransferPace(SystemClock::elapsedRealtime)
        fun fits(bytes: Long) = room() >= bytes + reserve
        val mover = ClipMove(source, checkpoint, { delay(it) }, awaitRoom = { bytes ->
            stayAwake()
            if (!fits(bytes)) {
                current.update { it.copy(phase = Phase.LIMIT) }
                pace.pause {
                    while (!fits(bytes)) {
                        stayAwake()
                        delay(LIMIT_MS)
                    }
                }
                current.update { it.copy(phase = Phase.TRANSFER) }
            }
        }, ::fits)
        val copied = AtomicLong()
        coroutineScope {
            val meter = launch {
                val speed = TransferSpeed(SystemClock::elapsedRealtime)
                while (true) {
                    val measured = speed.sample(copied.get())
                    current.update { it.copy(speed = measured) }
                    delay(SPEED_MS)
                }
            }
            for ((index, clip) in chosen.withIndex()) {
                reserve = maxOf(reserve, reserve(clip))
                val process = processes(clip)
                val preview = previews[clip.location]?.location
                val deletes = scenario.deletes && clip.previewOf == null
                val deletesPreview = if (scenario.files == Scenario.Files.BOTH) preview == null || preview in copiedPreviews else scenario.deletePreviews
                val spent = pace.spentMs
                val copiedBefore = copied.get()
                pace.skip(partial[clip.location] ?: 0)
                current.update { it.copy(file = clip.name, index = index + 1, doneBytes = before).mark(clip.location) { file -> file.copy(stage = Stage.MOVING) } }
                try {
                    val deleted = PhoneFile.open(contentResolver, clip, store.partial(clip), process, checkpoint,
                        created = { store.begin(clip, it) },
                        record = { uri, digest ->
                            // Processing can take the file as soon as the store knows it.
                            current.update {
                                it.mark(clip.location) { file ->
                                    file.copy(key = uri.toString(), stage = if (process) Stage.MOVED else Stage.DONE, done = clip.bytes,
                                        copied = copied.get() - copiedBefore, copyMs = pace.spentMs - spent)
                                }
                            }
                            store.finish(clip, uri, digest, scenario.id.takeIf { process }, originals[clip.previewOf])
                        },
                    ).use { file ->
                        var shown = 0L
                        var last = file.length
                        mover.run(clip, file, deletes, deletesPreview) { bytes ->
                            // A copy that starts over is shorter than before.
                            copied.addAndGet(maxOf(0, bytes - last))
                            last = bytes
                            val now = SystemClock.elapsedRealtime()
                            if (now - shown >= PROGRESS_MS || bytes == clip.bytes) {
                                shown = now
                                stayAwake()
                                val done = before + bytes
                                current.update {
                                    it.copy(doneBytes = done, leftMs = pace.leftMs(done, it.totalBytes), copiedBytes = copied.get(), copyMs = pace.spentMs)
                                        .mark(clip.location) { file -> file.copy(done = bytes) }
                                }
                            }
                        }
                    }
                    if (clip.previewOf != null) copiedPreviews += clip.location
                    processing.arrived()
                    current.update {
                        it.copy(moved = it.moved + 1, left = it.left - if (clip.location in exported) 0 else 1, copyMs = pace.spentMs, kept = it.kept + if (deletes && !deleted) 1 else 0)
                    }
                } catch (e: IOException) {
                    if (e is SourceLost || e is StorageFailure) throw e
                    FileLog.warning("Cannot verify a copy: ${e.message}")
                    current.update { it.copy(damaged = it.damaged + 1).mark(clip.location) { file -> file.copy(stage = Stage.DAMAGED) } }
                }
                before += clip.bytes
            }
            meter.cancel()
        }
        FileLog.warning("Export: moved ${state.value.moved} of ${chosen.size}, ${before / 1_000_000} MB in ${pace.spentMs / 1000} s")
    }

    private suspend fun processAll() {
        for (uri in store.unfinished) SizedDelivery.discard(contentResolver, uri.toUri())
        store.unfinished = emptySet()
        parts.mkdirs()
        parts.listFiles()?.forEach { it.delete() }
        gaps = GpsGaps()
        prepared.clear()
        store.fixes().forEach(gaps::add)
        val waiting = store.queued().mapNotNull { (uri, _) ->
            PhoneFile.name(contentResolver, uri)?.let {
                FileProgress(uri.toString(), it, PhoneFile.size(contentResolver, uri) ?: 0, Stage.MOVED, processes = true, preview = store.isPreview(uri))
            }
        }
        current.update { it.copy(files = waiting.map { file -> file.copy(done = file.bytes) } + it.files) }
        processing.run()
        store.processing = false
    }

    private suspend fun process(item: Pair<Uri, String>, index: Int, count: Int, canWait: Boolean): Boolean {
        val context = coroutineContext
        context.ensureActive()
        store.processing = true
        val uri = item.first
        val scenario = store.scenario(item.second)
        val name = PhoneFile.name(contentResolver, uri)
        // The owner removed the original or the scenario.
        if (name == null || scenario == null) {
            store.processed(uri)
            current.update { it.copy(files = it.files.filter { file -> file.key != uri.toString() }) }
            return true
        }
        // It is cut at the same moments as its original, so it waits for it.
        if (store.expectsOriginal(uri) && (canWait || state.value.failure != null)) {
            current.update { it.mark(uri.toString()) { file -> file.copy(stage = Stage.POSTPONED) } }
            return false
        }
        val preview = store.preview(uri)?.let { address -> PhoneFile.name(contentResolver, address)?.let { address to it } }
        val own = listOfNotNull(uri, preview?.first).map { it.toString() }
        fun mark(change: (FileProgress) -> FileProgress) = current.update { own.fold(it) { state, key -> state.mark(key, change) } }
        val video = name.endsWith(".mp4", ignoreCase = true)
        val gapMeters = scenario.gapMeters?.takeIf { scenario.gps && video }
        if (prepared[uri]?.let { waits(it, canWait) } == true) return false
        val output = scenario.folder?.let { FolderOutput(contentResolver, it.toUri()) } ?: GalleryOutput(contentResolver)
        stayAwake()
        current.update {
            it.copy(phase = if (transferred) Phase.PROCESSING else it.phase, processing = name, processIndex = index, processCount = count)
        }
        mark { file -> file.copy(stage = Stage.PROCESSING) }
        try {
            val checkpoint = {
                context.ensureActive()
                stayAwake()
            }
            val began = SystemClock.elapsedRealtime()
            if (video && uri !in prepared) {
                val input = contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open original")
                prepared[uri] = ParcelFileDescriptor.AutoCloseInputStream(input).use { source ->
                    val track = if (gapMeters == null) null else DjiLocationCopy.track(source.channel, checkpoint)
                    track?.fixes?.forEach(gaps::add)
                    Prepared(SizedDelivery.cuts(source, scenario.partBytes, checkpoint), track)
                }
            }
            val known = prepared[uri]
            if (known != null && waits(known, canWait)) {
                gaps.last?.let { store.wait(uri, it) }
                mark { file -> file.copy(stage = Stage.POSTPONED) }
                return false
            }
            var shown = 0L
            val result = SizedDelivery.deliver(contentResolver, uri, name, video, preview, output, parts,
                scenario.gps, scenario.partBytes, known?.cuts.orEmpty(),
                { startUs -> known?.track?.let { track -> gapMeters?.let { gaps.estimate(track.startMs + startUs / 1000, it) } } },
                { store.unfinished += it.toString() },
                { done, total ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - shown >= PROGRESS_MS) {
                        shown = now
                        mark { file -> file.copy(processed = (file.bytes * (done.toDouble() / total)).toLong()) }
                    }
                }, checkpoint)
            // The results are complete from here on, even if the original cannot be removed.
            store.unfinished = emptySet()
            for (done in listOfNotNull(uri, preview?.first)) {
                store.processed(done)
                if (contentResolver.delete(done, null, null) == 0) FileLog.warning("Cannot delete a processed original")
            }
            current.update { it.copy(processed = it.processed + own.size, withoutLocation = it.withoutLocation + if (result.withoutLocation > 0) 1 else 0,
                estimated = it.estimated + if (result.estimated > 0) 1 else 0) }
            mark { file ->
                    file.copy(stage = Stage.DONE, processMs = SystemClock.elapsedRealtime() - began, parts = result.parts, place = when {
                        !video || !scenario.gps -> null
                        result.withoutLocation > 0 -> Place.NONE
                        result.estimated > 0 -> Place.ESTIMATED
                        else -> Place.TAGGED
                    })
                }
            FileLog.warning("Processed a file into ${result.parts} part(s), ${result.withoutLocation} without location, ${result.estimated} estimated")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Media codecs and storage providers fail with many unchecked types. The original stays queued.
            FileLog.warning("Cannot process a file: ${e.javaClass.simpleName}")
            store.unfinished = emptySet()
            current.update { it.copy(unprocessed = it.unprocessed + own.size) }
            mark { file -> file.copy(stage = Stage.UNPROCESSED) }
        } finally {
            current.update { it.copy(processing = null) }
        }
        prepared.remove(uri)
        return true
    }

    /** After a failed transfer the next recording can still come with the next run. */
    private fun waits(video: Prepared, canWait: Boolean) = (canWait || state.value.failure != null) && video.track != null &&
        gaps.needsLater(video.track, video.track.startMs + (video.cuts.lastOrNull()?.startUs ?: 0) / 1000)

    companion object {
        private const val CHANNEL = "camera_export"
        private const val ID = 43
        private const val STOP = "io.longday.openaction.STOP_EXPORT"
        private const val WAKE_MS = 10 * 60_000L
        private const val WAKE_RENEW_MS = 60_000L
        private const val LIMIT_MS = 3000L
        private const val PROGRESS_MS = 500L
        private const val SPEED_MS = 1000L
        private const val NOTIFY_MS = 1000L

        private val current = MutableStateFlow(ExportState())
        val state: StateFlow<ExportState> = current
        private var handoff: Handoff? = null
        @Volatile private var choice: CompletableDeferred<Set<String>>? = null

        val active get() = current.value.phase != Phase.OFF

        /** Processing leaves the camera free for Files and Remote. */
        val holdsCamera get() = current.value.phase !in setOf(Phase.OFF, Phase.PROCESSING)

        /** Takes over [source] and closes it on the main thread. [remote] gets the camera when it starts to record. */
        fun start(context: Context, scenario: Scenario, source: ExportSource, camera: String?, remote: Remote? = null) {
            check(!active)
            handoff = Handoff(scenario, source, remote)
            remote?.let { GpsService.standBy(context, it.camera, it.cadence) }
            begin(context, ExportState(Phase.READING, System.currentTimeMillis(), scenario = scenario.name,
                usb = source is UsbSource, camera = camera))
        }

        /** Processes originals that an earlier run left in the inbox. */
        fun process(context: Context) {
            if (!active) begin(context, ExportState(Phase.PROCESSING, System.currentTimeMillis()))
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
            begin(context, ExportState(Phase.PROCESSING, System.currentTimeMillis(), failure = Failure.CONNECTION))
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
