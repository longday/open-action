package io.longday.openaction.ui

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.text.format.Formatter
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.longday.openaction.R
import io.longday.openaction.export.ExportService
import io.longday.openaction.export.ExportState
import io.longday.openaction.export.ExportState.Phase

/** Progress and result of a run in [view], on its own screen and in My cameras. */
internal class ExportRun(private val view: View, scrolls: Boolean) {
    private val context = view.context
    private val files = ExportFiles(view.findViewById(R.id.exportFiles), scrolls)

    init { view.findViewById<View>(R.id.exportStop).setOnClickListener { ExportService.stop(context) } }

    private fun text(id: Int) = view.findViewById<TextView>(id)

    private fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)

    /** Returns whether there is anything to show. */
    fun show(state: ExportState): Boolean {
        text(R.id.exportStatus).text = state.describe(context)
        showProgress(state)
        files.show(state.files)
        view.findViewById<View>(R.id.exportStop).apply {
            isVisible = state.phase != Phase.OFF
            isEnabled = state.phase != Phase.STOPPING
        }
        return text(R.id.exportStatus).text.isNotEmpty()
    }

    private fun showProgress(state: ExportState) {
        val transferring = state.phase == Phase.TRANSFER || state.phase == Phase.LIMIT
        val running = transferring || state.phase == Phase.PROCESSING
        val transfer = running && state.count > 0
        val work = if (running) state.work() else null
        view.findViewById<LinearProgressIndicator>(R.id.exportProgress).apply {
            val unknown = !transfer || state.totalBytes == 0L
            if (isIndeterminate != unknown) {
                // The indicator refuses to change its mode while it is visible.
                isVisible = false
                isIndeterminate = unknown
            }
            isVisible = transfer || state.phase != Phase.OFF && work == null
            if (!unknown) setProgressCompat((state.doneBytes * max / state.totalBytes).toInt(), false)
        }
        text(R.id.exportListed).apply {
            isVisible = state.phase != Phase.OFF && state.listed > 0
            text = context.getString(R.string.export_listed, state.listed, state.fresh)
        }
        view.findViewById<View>(R.id.exportAmounts).isVisible = transfer
        text(R.id.exportBytes).text = context.getString(R.string.export_total_moved, size(state.doneBytes), size(state.totalBytes))
        text(R.id.exportSpeed).text = state.speed?.takeIf { state.phase == Phase.TRANSFER }?.let { context.getString(R.string.export_speed, size(it)) }
        text(R.id.exportLeft).apply {
            isVisible = transfer
            text = listOfNotNull(
                context.getString(R.string.export_total_files, state.moved, state.count),
                if (transferring && state.leftMs > 0) context.getString(R.string.export_time_left, duration(state.leftMs)) else null,
            ).joinToString(" · ")
        }
        view.findViewById<View>(R.id.exportWork).isVisible = work != null
        if (work != null) {
            view.findViewById<LinearProgressIndicator>(R.id.exportWorkProgress).apply {
                setProgressCompat(if (work.bytes == 0L) 0 else (work.doneBytes * max / work.bytes).toInt(), false)
            }
            text(R.id.exportWorkBytes).text = context.getString(R.string.export_total_processed, size(work.doneBytes), size(work.bytes))
            text(R.id.exportWorkFiles).text = context.getString(R.string.export_total_files, work.doneFiles, work.files)
        }
    }

    private fun duration(ms: Long): String {
        val minutes = maxOf(1, ms / 60_000)
        val parts = listOf(Measure(minutes / 60, MeasureUnit.HOUR), Measure(minutes % 60, MeasureUnit.MINUTE))
        return MeasureFormat.getInstance(context.resources.configuration.locales[0], MeasureFormat.FormatWidth.SHORT)
            .formatMeasures(*parts.filter { it.number != 0L }.toTypedArray())
    }
}
