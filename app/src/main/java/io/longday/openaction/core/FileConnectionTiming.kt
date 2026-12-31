package io.longday.openaction.core

import android.content.SharedPreferences
import androidx.core.content.edit

internal enum class FileStep { SEARCH, BLUETOOTH, PAIR, ACCESS_POINT, WIFI, CHANNEL, FILES, LISTING, TOTAL }

internal data class StepTimes(val last: Long, val sum: Long, val count: Long) {
    val average get() = sum / count
    fun adding(ms: Long) = StepTimes(ms, sum + ms, count + 1)
}

/** One foreground attempt that ends with [last]. Skipped steps have no sample, not a zero-duration sample. */
internal class FileConnectionTiming(
    val address: String, private val first: FileStep, private val start: Long, val last: FileStep = FileStep.FILES,
) {
    /** The finished share of the current step, when it can be counted. */
    var share: Float? = null
    var current = first
        private set
    private var since = start
    private val completed = LongArray(FileStep.entries.size) { -1 }

    fun advance(next: FileStep, now: Long) {
        if (next <= current) return
        completed[current.ordinal] = now - since
        current = next
        share = null
        since = now
    }

    fun elapsed(step: FileStep, now: Long): Long? = when {
        step == FileStep.TOTAL -> now - start
        step == current -> now - since
        else -> completed[step.ordinal].takeIf { it >= 0 }
    }

    /** A slow step is still in progress until its completion event arrives. */
    fun stepProgress(now: Long, history: Map<FileStep, StepTimes>): Int? {
        share?.let { return (it * 100).toInt().coerceAtMost(95) }
        val average = history[current]?.average ?: return null
        if (average <= 0) return null
        return ((now - since) * 100 / average).coerceAtMost(95).toInt()
    }

    /** Average durations determine step widths. Without a full baseline count finished steps only. */
    fun progress(now: Long, history: Map<FileStep, StepTimes>): Int {
        var total = 0L
        var done = 0L
        for (index in first.ordinal..last.ordinal) {
            val step = FileStep.entries[index]
            val weight = history[step]?.average
            if (weight == null || weight <= 0) {
                return (current.ordinal - first.ordinal) * 100 / (last.ordinal + 1 - first.ordinal)
            }
            total += weight
            if (step < current) done += weight
            if (step == current) done += (share?.let { (it * weight).toLong() } ?: (now - since)).coerceAtMost(weight * 95 / 100)
        }
        return (done * 100 / total).coerceAtMost(99).toInt()
    }

    fun result(now: Long, previous: Map<FileStep, StepTimes>): Map<FileStep, StepTimes> {
        val updated = previous.toMutableMap()
        for (step in FileStep.entries) {
            // A Wi-Fi retry skips discovery and pairing, and an export can open Files instead. Their totals aren't comparable.
            if (step == FileStep.TOTAL && (first > FileStep.BLUETOOTH || current < last)) continue
            val ms = elapsed(step, now) ?: continue
            updated[step] = previous[step]?.adding(ms) ?: StepTimes(ms, ms, 1)
        }
        return updated
    }
}

internal object FileConnectionHistory {
    /** An export has more steps than Files, so only its total is separate. */
    private fun prefix(address: String, step: FileStep, export: Boolean) =
        "files_time_${address.uppercase()}_${if (export && step == FileStep.TOTAL) "EXPORT" else step.name}_"

    fun load(prefs: SharedPreferences, address: String, export: Boolean) = buildMap {
        for (step in FileStep.entries) {
            val key = prefix(address, step, export)
            val count = prefs.getLong(key + "count", 0)
            if (count > 0) put(step, StepTimes(prefs.getLong(key + "last", 0), prefs.getLong(key + "sum", 0), count))
        }
    }

    fun save(prefs: SharedPreferences, address: String, export: Boolean, times: Map<FileStep, StepTimes>) = prefs.edit {
        for ((step, values) in times) {
            val key = prefix(address, step, export)
            putLong(key + "last", values.last)
            putLong(key + "sum", values.sum)
            putLong(key + "count", values.count)
        }
    }

    fun forget(editor: SharedPreferences.Editor, address: String) {
        for (step in FileStep.entries) for (export in listOf(false, true)) {
            val key = prefix(address, step, export)
            editor.remove(key + "last").remove(key + "sum").remove(key + "count")
        }
    }
}
