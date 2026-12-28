package io.longday.openaction.core

import io.longday.openaction.cameraPrefs
import android.content.Context
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Process-wide "Save logs" file writer, shared by the UI and the background services.
 *
 * It deliberately does **not** live on the Activity: GPS sync runs as a foreground service and the
 * user is typically out with the phone (screen off, Activity destroyed, no adb in sight), so the
 * R-SDK/GPS lines have to keep landing in the file after the UI is gone. Every write is flushed, so
 * whatever happened is on disk even if the process is later killed.
 *
 * Files: `<externalFilesDir>/logs/open_action_<yyyyMMdd_HHmmss>.log`, newest 5 kept. Pull with
 * `adb pull /sdcard/Android/data/io.longday.openaction/files/logs/`.
 *
 * Never write coordinates or credentials here — this file is meant to be shared around.
 */
object FileLog {
    private const val KEY_ENABLED = "save_logs"
    private const val KEEP = 5
    private const val RECENT = 5000

    // Kept for the in-app log even when file logging is off.
    private val recent = ArrayDeque<String>()
    private var written = 0L
    private val lock = Any()
    private var writer: Writer? = null
    private var file: File? = null

    fun logsDir(ctx: Context): File = File(ctx.getExternalFilesDir(null), "logs").apply { mkdirs() }

    /** True while a log file is open. */
    fun isOn(): Boolean = synchronized(lock) { writer != null }

    /** The file currently (or most recently) being written, or null if none this process. */
    fun currentFile(): File? = synchronized(lock) { file }

    /** Open a session log if the user's "Save logs" toggle is on. Idempotent + safe from any thread. */
    fun startIfEnabled(ctx: Context) {
        val on = ctx.cameraPrefs.getBoolean(KEY_ENABLED, false)
        if (on) start(ctx)
    }

    /** Open a new timestamped session log, pruning to the [KEEP] newest. No-op if already open. */
    fun start(ctx: Context) {
        synchronized(lock) {
            if (writer != null) return
            runCatching {
                val dir = logsDir(ctx)
                dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
                    ?.sortedByDescending { it.lastModified() }?.drop(KEEP - 1)?.forEach { it.delete() }
                val name = "open_action_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.log"
                val f = File(dir, name)
                file = f
                writer = BufferedWriter(FileWriter(f, true))
                writeLocked("=== saving logs to ${f.absolutePath} ===")
                writeLocked(environmentLine(ctx))
            }.onFailure { android.util.Log.e("Open Action", "FileLog.start failed", it) }
        }
    }

    /**
     * Which build and which Android produced the log, so a tester's log is not read against the wrong
     * code. Deliberately no device model: this file is shared publicly.
     */
    private fun environmentLine(ctx: Context): String {
        val app = runCatching {
            val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            "${p.versionName} (${p.longVersionCode})"
        }.getOrDefault("?")
        return "app $app · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})"
    }

    fun stop() {
        synchronized(lock) {
            val w = writer ?: return
            writer = null
            runCatching { w.flush(); w.close() }
        }
    }

    fun failure(operation: String, cause: Throwable) = warning(describeFailure(operation, cause))

    internal fun warning(line: String) {
        android.util.Log.w("Open Action", line)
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
        val line = "[${SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())}] $s"
        if (recent.size == RECENT) recent.removeFirst()
        recent.addLast(line)
        written++
        val w = writer ?: return
        runCatching { w.write("$line\n"); w.flush() }
    }
}
