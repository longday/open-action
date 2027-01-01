package io.longday.openaction.core

import android.app.ActivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.edit
import io.longday.openaction.cameraPrefs
import android.content.Context
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Process-wide "Save logs" file writer, shared by the UI and the background services.
 *
 * It deliberately does **not** live on the Activity: GPS sync runs as a foreground service and the
 * user is typically out with the phone (screen off, Activity destroyed, no adb in sight), so the
 * R-SDK/GPS lines have to keep landing in the file after the UI is gone. Every write is flushed, so
 * whatever happened is on disk even if the process is later killed.
 *
 * Files: one per day in the folder the owner chose, see [LogFolder]. Without it, or when it does not open:
 * `<externalFilesDir>/logs/open_action_<yyyyMMdd_HHmmss>.log`, newest 5 kept. Pull with
 * `adb pull /sdcard/Android/data/io.longday.openaction/files/logs/`.
 *
 * Never write coordinates or credentials here — this file is meant to be shared around.
 */
object FileLog {
    private const val KEY_ENABLED = "save_logs"
    private const val KEY_EXIT = "logged_exit"
    private const val KEEP = 5
    private const val RECENT = 5000
    private const val BEAT_MS = 60_000L

    // Kept for the in-app log even when file logging is off.
    private val recent = ArrayDeque<String>()
    private var written = 0L
    private val lock = Any()
    private var writer: Writer? = null
    private var file: File? = null
    private var app: Context? = null
    /** Set while logging is on, also while the file opens. */
    private var session: Any? = null
    /** The day of the open file in the chosen folder. */
    private var folderDay: String? = null

    /** What the app is doing, for the line that shows once a minute that the log is being written. Main thread only. */
    @Volatile var activity: (() -> String)? = null

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val beat = object : Runnable {
        override fun run() {
            if (!isOn()) return
            renew("Log: still writing; ${activity?.invoke() ?: "no camera work in the background"}")
            main.postDelayed(this, BEAT_MS)
        }
    }

    /** The chosen folder did not open, so the log goes to the app's own folder. */
    @Volatile var folderFailed = false
        private set

    fun logsDir(ctx: Context): File = File(ctx.getExternalFilesDir(null), "logs").apply { mkdirs() }

    fun isOn(): Boolean = synchronized(lock) { session != null }

    /** The file currently (or most recently) being written in the app's own folder, or null if none this process. */
    fun currentFile(): File? = synchronized(lock) { file }

    /** Open a session log if the user's "Save logs" toggle is on. Idempotent + safe from any thread. */
    fun startIfEnabled(ctx: Context) {
        val on = ctx.cameraPrefs.getBoolean(KEY_ENABLED, false)
        if (on) start(ctx)
    }

    /** Open the log. No-op if already open. */
    fun start(ctx: Context) {
        synchronized(lock) {
            if (session != null) return
            app = ctx.applicationContext
            open(ctx.applicationContext)
        }
        main.removeCallbacks(beat)
        main.postDelayed(beat, BEAT_MS)
    }

    /**
     * File managers show the old size until the file closes, and a deleted file takes lines without a trace. So the
     * day's file is opened anew, which also creates it again and returns to a folder that did not open before.
     * [line] goes to the new file before the old one closes, so the size includes it.
     */
    private fun renew(line: String) {
        val (ctx, current) = synchronized(lock) { (app ?: return) to session }
        // Without a day and a failure the first opening is not finished.
        val folder = LogFolder.chosen(ctx)?.takeIf { synchronized(lock) { folderDay != null || folderFailed } } ?: return write(line)
        val day = time("yyyyMMdd")
        thread(name = "log-renew") {
            val opened = runCatching { LogFolder.open(ctx.contentResolver, folder, day) }
            synchronized(lock) {
                val next = opened.getOrNull()
                var unused = next
                if (session === current && next != null && folderDay.let { it == null || it == day }) {
                    unused = writer
                    writer = next
                    if (folderDay == null) {
                        folderDay = day
                        folderFailed = false
                        file = null
                        append("[${time("HH:mm:ss.SSS")}] === ${environmentLine(ctx)} ===")
                    }
                } else if (session === current && next == null && folderDay != null) {
                    unused = writer
                    writer = null
                    open(ctx)
                }
                writeLocked(line)
                unused?.let { runCatching { it.close() } }
            }
        }
    }

    /** The app cannot log its own killing, but Android keeps the times and the reasons. Each is written once, into an open file. */
    private fun writeExits(ctx: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching {
            val prefs = ctx.cameraPrefs
            val seen = prefs.getLong(KEY_EXIT, 0L)
            val exits = ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0)
                .filter { it.timestamp > seen }.sortedBy { it.timestamp }
            val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            for (exit in exits) writeLocked("Process ended at ${format.format(Date(exit.timestamp))}: $exit")
            exits.lastOrNull()?.let { prefs.edit { putLong(KEY_EXIT, it.timestamp) } }
        }.onFailure { failure("Logs: read exit reasons", it) }
    }

    private fun open(ctx: Context) {
        val current = Any()
        session = current
        folderDay = null
        folderFailed = false
        val folder = LogFolder.chosen(ctx) ?: return openOwn(ctx)
        file = null
        val from = written
        val day = time("yyyyMMdd")
        thread(name = "log-open") {
            val opened = runCatching { LogFolder.open(ctx.contentResolver, folder, day) }
            synchronized(lock) {
                if (session !== current) {
                    opened.getOrNull()?.let { runCatching { it.close() } }
                    return@thread
                }
                // Lines that came while the file was opening.
                val pending = since(from).first
                opened.onSuccess {
                    folderDay = day
                    writer = it
                    append("[${time("HH:mm:ss.SSS")}] === ${environmentLine(ctx)} ===")
                    pending.forEach(::append)
                    writeExits(ctx)
                }.onFailure {
                    folderFailed = true
                    openOwn(ctx)
                    pending.forEach(::append)
                    failure("Logs: open the chosen folder", it)
                }
            }
        }
    }

    /** A new timestamped session log, pruning to the [KEEP] newest. */
    private fun openOwn(ctx: Context) {
        runCatching {
            val dir = logsDir(ctx)
            dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
                ?.sortedByDescending { it.lastModified() }?.drop(KEEP - 1)?.forEach { it.delete() }
            val f = File(dir, "open_action_${time("yyyyMMdd_HHmmss")}.log")
            file = f
            writer = BufferedWriter(FileWriter(f, true))
            writeLocked("=== saving logs to ${f.absolutePath} ===")
            writeLocked(environmentLine(ctx))
            writeExits(ctx)
        }.onFailure {
            session = null
            Log.e("Open Action", "FileLog.start failed", it)
        }
    }

    private fun time(pattern: String) = SimpleDateFormat(pattern, Locale.US).format(Date())

    /**
     * Which build and which Android produced the log, so a tester's log is not read against the wrong
     * code. Deliberately no device model: this file is shared publicly.
     */
    private fun environmentLine(ctx: Context): String {
        val app = runCatching {
            val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            "${p.versionName} (${p.longVersionCode})"
        }.getOrDefault("?")
        return "app $app · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
    }

    fun stop() {
        synchronized(lock) {
            session = null
            folderDay = null
            folderFailed = false
            val w = writer ?: return
            writer = null
            runCatching { w.flush(); w.close() }
        }
    }

    fun failure(operation: String, cause: Throwable) = warning(describeFailure(operation, cause))

    internal fun warning(line: String) {
        Log.w("Open Action", line)
        write(line)
    }

    /** Append a timestamped line to the in-app log, and to the file when it is on. Safe from any thread. */
    fun write(s: String) = synchronized(lock) { writeLocked(s) }

    /** Lines after the first [seen], as far as they are still kept, and the total to pass next time. */
    fun since(seen: Long): Pair<List<String>, Long> = synchronized(lock) {
        val fresh = (written - seen).coerceIn(0L, recent.size.toLong()).toInt()
        recent.subList(recent.size - fresh, recent.size).toList() to written
    }

    private fun writeLocked(s: String) {
        val now = time("yyyyMMdd HH:mm:ss.SSS")
        val ctx = app
        if (ctx != null && folderDay.let { it != null && !now.startsWith(it) }) {
            writer?.let { runCatching { it.close() } }
            writer = null
            open(ctx)
        }
        val line = "[${now.substringAfter(' ')}] $s"
        if (recent.size == RECENT) recent.removeFirst()
        recent.addLast(line)
        written++
        append(line)
    }

    private fun append(line: String) {
        val w = writer ?: return
        runCatching { w.write("$line\n"); w.flush() }
    }
}
