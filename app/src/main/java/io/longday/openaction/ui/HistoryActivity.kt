package io.longday.openaction.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.ArrayAdapter
import android.widget.ListView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.longday.openaction.R
import io.longday.openaction.export.ExportService
import io.longday.openaction.export.ExportState
import io.longday.openaction.export.ExportStore
import io.longday.openaction.export.FileProgress
import io.longday.openaction.export.FileProgress.Place
import io.longday.openaction.export.FileProgress.Stage
import io.longday.openaction.export.HistoryRun
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Every export with its files. Without an id in the intent, the list of all runs. */
class HistoryActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setPanelContent(R.layout.activity_history, R.id.historyRoot, R.id.historyToolbar)
        val history = ExportStore(this).history
        val list = findViewById<ListView>(R.id.historyRows)
        val id = intent.getLongExtra(RUN, 0)
        var runs = emptyList<HistoryRun>()
        if (id == 0L) list.setOnItemClickListener { _, _, position, _ ->
            startActivity(Intent(this, HistoryActivity::class.java).putExtra(RUN, runs[position].id))
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // The service saves the run when a file changes its stage.
                ExportService.state.distinctUntilChangedBy { state -> state.phase to state.files.map { it.stage } }.collect {
                    val rows = withContext(Dispatchers.IO) {
                        if (id == 0L) {
                            runs = history.runs()
                            runs.map(::summary)
                        } else history.run(id).let { run -> listOf(summary(run)) + run.files.map { label(it, going(run)) } }
                    }
                    val place = list.onSaveInstanceState()
                    list.adapter = object : ArrayAdapter<CharSequence>(this@HistoryActivity, R.layout.item_history, rows) {
                        override fun isEnabled(position: Int) = id == 0L
                        override fun areAllItemsEnabled() = id == 0L
                    }
                    list.onRestoreInstanceState(place)
                    list.isVisible = rows.isNotEmpty()
                    findViewById<View>(R.id.historyEmpty).isVisible = rows.isEmpty()
                }
            }
        }
    }

    private fun going(run: HistoryRun) = run.endedMs == null && ExportService.state.value.let { it.phase != ExportState.Phase.OFF && it.id == run.id }

    private fun summary(run: HistoryRun): CharSequence {
        val moved = run.files.count { it.copyMs != null }
        val title = listOfNotNull(date(this, run.startedMs), run.scenario.ifEmpty { null },
            run.usb?.let { getString(if (it) R.string.export_usb else R.string.export_wifi) }).joinToString(" · ")
        val warning = when {
            run.failure != null -> getString(run.failure.message)
            run.stopped -> getString(R.string.export_run_stopped)
            run.endedMs == null && !going(run) -> getString(R.string.export_run_cut)
            else -> null
        }
        fun stage(wanted: Stage) = run.files.count { it.stage == wanted }
        fun place(wanted: Place) = run.files.count { it.place == wanted }
        val lines = buildList {
            if (going(run)) add(getString(R.string.export_run_going))
            if (moved > 0) {
                add(getString(R.string.export_moved, moved) + " · " + size(run.files.filter { it.copyMs != null }.sumOf { it.bytes }))
                add(getString(R.string.export_run_copy, pace(run.copyMs, run.copiedBytes)))
            }
            for ((message, count) in listOf(
                R.string.export_processed to run.files.count { it.processMs > 0 },
                R.string.export_estimated to place(Place.ESTIMATED),
                R.string.export_without_location to place(Place.NONE),
                R.string.export_unprocessed to stage(Stage.UNPROCESSED),
                R.string.export_damaged to stage(Stage.DAMAGED),
            )) if (count > 0) add(getString(message, count))
            if (run.endedMs != null) add(getString(R.string.export_run_total, duration(run.endedMs - run.startedMs)))
        }
        return text(title, warning, lines)
    }

    private fun label(file: FileProgress, going: Boolean): CharSequence {
        val stage = when (file.stage) {
            // Percentages live only on the export card.
            Stage.WAITING, Stage.MOVING -> if (going) R.string.export_file_waiting else R.string.export_file_left
            Stage.MOVED, Stage.POSTPONED, Stage.PROCESSING -> if (going) R.string.export_file_moved else R.string.export_run_unprocessed
            else -> file.stage.label
        }
        val failed = file.stage == Stage.DAMAGED || file.stage == Stage.UNPROCESSED
        return text(file.name, if (failed) getString(stage) else null, listOfNotNull(
            if (failed) size(file.bytes) else getString(stage) + " · " + size(file.bytes),
            file.copyMs?.let { getString(R.string.export_run_copy, pace(it, file.copied)) },
            if (file.processMs > 0) getString(R.string.export_run_work, duration(file.processMs)) else null,
            listOfNotNull(file.place?.let { getString(it.label) }, if (file.parts > 1) getString(R.string.export_run_parts, file.parts) else null)
                .joinToString(" · ").ifEmpty { null },
        ))
    }

    private fun text(title: String, warning: String?, lines: List<String>) = SpannableStringBuilder(title).apply {
        setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        fun add(line: String, color: Int) {
            val start = append('\n').length
            append(line)
            setSpan(RelativeSizeSpan(.875f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(getColor(color)), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        warning?.let { add(it, R.color.panel_warning) }
        for (line in lines) add(line, R.color.panel_muted)
    }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(this, bytes)

    /** Time and average speed. */
    private fun pace(ms: Long, bytes: Long) =
        if (ms == 0L) duration(ms) else duration(ms) + ", " + getString(R.string.export_speed, size(bytes * 1000 / ms))

    private fun duration(ms: Long): String {
        val seconds = maxOf(1, (ms + 500) / 1000)
        val parts = if (seconds < 3600) listOf(Measure(seconds / 60, MeasureUnit.MINUTE), Measure(seconds % 60, MeasureUnit.SECOND))
        else listOf(Measure(seconds / 3600, MeasureUnit.HOUR), Measure(seconds / 60 % 60, MeasureUnit.MINUTE))
        return MeasureFormat.getInstance(resources.configuration.locales[0], MeasureFormat.FormatWidth.SHORT)
            .formatMeasures(*parts.filter { it.number != 0L }.toTypedArray())
    }

    companion object {
        private const val RUN = "run"

        fun open(context: Context) = context.startActivity(Intent(context, HistoryActivity::class.java))

        internal fun date(context: Context, ms: Long): String =
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(context.resources.configuration.locales[0]).format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
    }
}
