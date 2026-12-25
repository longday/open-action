package io.longday.openaction.core

import android.content.SharedPreferences
import androidx.core.content.edit

internal enum class FileStep { SEARCH, BLUETOOTH, PAIR, ACCESS_POINT, WIFI, CHANNEL, FILES, TOTAL }

internal data class StepTimes(val last: Long, val sum: Long, val count: Long) {
    val average get() = sum / count
    fun adding(ms: Long) = StepTimes(ms, sum + ms, count + 1)
}

/** One foreground Files attempt. Skipped steps have no sample, not a zero-duration sample. */
internal class FileConnectionTiming(val address: String, private val first: FileStep, private val start: Long) {
    var current = first
        private set
    private var since = start
    private val completed = LongArray(FileStep.entries.size) { -1 }

    fun advance(next: FileStep, now: Long) {
        if (next <= current) return
        completed[current.ordinal] = now - since
        current = next
        since = now
    }

    fun elapsed(step: FileStep, now: Long): Long? = when {
        step == FileStep.TOTAL -> now - start
        step == current -> now - since
        else -> completed[step.ordinal].takeIf { it >= 0 }
    }

    /** A slow step is still in progress until its completion event arrives. */
    fun stepProgress(now: Long, history: Map<FileStep, StepTimes>): Int? {
        val average = history[current]?.average ?: return null
        if (average <= 0) return null
        return ((now - since) * 100 / average).coerceAtMost(95).toInt()
    }

    /** Average durations determine step widths. Without a full baseline count finished steps only. */
    fun progress(now: Long, history: Map<FileStep, StepTimes>): Int {
        var total = 0L
        var done = 0L
        for (index in first.ordinal until FileStep.TOTAL.ordinal) {
            val step = FileStep.entries[index]
            val weight = history[step]?.average
            if (weight == null || weight <= 0) {
                return (current.ordinal - first.ordinal) * 100 / (FileStep.TOTAL.ordinal - first.ordinal)
            }
            total += weight
            if (step < current) done += weight
            if (step == current) done += (now - since).coerceAtMost(weight * 95 / 100)
        }
        return (done * 100 / total).coerceAtMost(99).toInt()
    }

    fun result(now: Long, previous: Map<FileStep, StepTimes>): Map<FileStep, StepTimes> {
        val updated = previous.toMutableMap()
        for (step in FileStep.entries) {
            // A Wi-Fi retry skips discovery and pairing, so its total isn't comparable.
            if (step == FileStep.TOTAL && first > FileStep.BLUETOOTH) continue
            val ms = elapsed(step, now) ?: continue
            updated[step] = previous[step]?.adding(ms) ?: StepTimes(ms, ms, 1)
        }
        return updated
    }
}

internal object FileConnectionHistory {
    private fun prefix(address: String, step: FileStep) = "files_time_${address.uppercase()}_${step.name}_"

    fun load(prefs: SharedPreferences, address: String) = buildMap {
        for (step in FileStep.entries) {
            val key = prefix(address, step)
            val count = prefs.getLong(key + "count", 0)
            if (count > 0) put(step, StepTimes(prefs.getLong(key + "last", 0), prefs.getLong(key + "sum", 0), count))
        }
    }

    fun save(prefs: SharedPreferences, address: String, times: Map<FileStep, StepTimes>) = prefs.edit {
        for ((step, values) in times) {
            val key = prefix(address, step)
            putLong(key + "last", values.last)
            putLong(key + "sum", values.sum)
            putLong(key + "count", values.count)
        }
    }

    fun forget(editor: SharedPreferences.Editor, address: String) {
        for (step in FileStep.entries) {
            val key = prefix(address, step)
            editor.remove(key + "last").remove(key + "sum").remove(key + "count")
        }
    }
}
