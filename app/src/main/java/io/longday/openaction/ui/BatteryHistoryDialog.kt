package io.longday.openaction.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import io.longday.openaction.R
import io.longday.openaction.core.BatteryHistory
import io.longday.openaction.core.BatterySeries
import io.longday.openaction.core.ConnectionSeries
import java.util.Date
import kotlin.math.roundToInt

internal enum class HistoryKind(val title: Int) {
    BATTERY(R.string.battery_history_title),
    STORAGE(R.string.sd_history_title),
    CONNECTIONS(R.string.connection_history_title),
}

internal fun showHistoryDialog(context: Context, sources: List<Pair<String, String>>, selected: String?,
    kind: HistoryKind = HistoryKind.BATTERY) {
    val density = context.resources.displayMetrics.density
    fun dp(n: Int) = (n * density).roundToInt()
    fun spinner(labels: List<String>) = Spinner(context).apply {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
    }
    val source = spinner(sources.map { it.second })
    val range = spinner(listOf(R.string.battery_history_one_min, R.string.battery_history_five_min,
        R.string.battery_history_hour, R.string.battery_history_day, R.string.battery_history_week).map(context::getString))
    source.setSelection(sources.indexOfFirst { it.first == selected }.coerceAtLeast(0))
    range.setSelection(1)

    val message = TextView(context)
    val connections = kind == HistoryKind.CONNECTIONS
    val chart = if (kind == HistoryKind.STORAGE) null else HistoryChart(context, connections)
    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(12))
        if (kind != HistoryKind.BATTERY) addView(TextView(context).apply {
            text = sources.single().second
            textSize = 17f
        }) else addView(source, LinearLayout.LayoutParams(-1, dp(48)))
        addView(range, LinearLayout.LayoutParams(-1, dp(48)))
        if (chart != null) addView(chart, LinearLayout.LayoutParams(-1, dp(if (connections) 56 else 178)))
        addView(message)
    }
    val dialog = AlertDialog.Builder(context).setTitle(kind.title)
        .setView(android.widget.ScrollView(context).apply { addView(content) })
        .setPositiveButton(android.R.string.ok, null).create()
    val main = Handler(Looper.getMainLooper())
    var revision = 0
    fun reload() {
        if (!dialog.isShowing) return
        val key = if (kind == HistoryKind.BATTERY) sources.getOrNull(source.selectedItemPosition)?.first ?: return
            else sources.single().first
        val window = BatterySeries.windows.getOrNull(range.selectedItemPosition) ?: return
        val end = System.currentTimeMillis()
        val request = ++revision
        if (chart == null) {
            BatteryHistory.loadStorage(context, key, end, window) { result ->
                if (!dialog.isShowing || request != revision) return@loadStorage
                val data = result.getOrNull()
                message.text = when {
                    result.isFailure -> context.getString(R.string.sd_history_unavailable)
                    data == null -> context.getString(R.string.battery_history_empty)
                    else -> storageSummary(context, data)
                }
            }
            return
        }
        if (connections) {
            BatteryHistory.loadConnections(context, key, end, window) { intervals ->
                if (!dialog.isShowing || request != revision) return@loadConnections
                chart.update(emptyList(), end, window, intervals.orEmpty())
                message.text = when {
                    intervals == null -> context.getText(R.string.connection_history_error)
                    intervals.isEmpty() -> context.getText(R.string.connection_history_empty)
                    else -> connectionSummary(context, intervals, end, window)
                }
            }
            return
        }
        BatteryHistory.load(context, key, end, window) { segments ->
            if (dialog.isShowing && request == revision) {
                chart.update(segments.orEmpty(), end, window)
                val last = segments?.lastOrNull()?.lastOrNull()
                val text = when {
                    segments == null -> context.getText(R.string.battery_history_unavailable)
                    last == null -> context.getText(R.string.battery_history_empty)
                    else -> context.getString(R.string.battery_history_latest, last.level,
                        context.readingTime(last.at))
                }
                message.text = text
            }
        }
    }
    val tick = object : Runnable {
        override fun run() {
            if (!dialog.isShowing) return
            reload()
            main.postDelayed(this, BatterySeries.INTERVAL)
        }
    }
    val listener = object : AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            message.text = ""
            chart?.update(emptyList(), System.currentTimeMillis(),
                BatterySeries.windows.getOrNull(range.selectedItemPosition) ?: BatterySeries.windows[1])
            reload()
        }
    }
    source.onItemSelectedListener = listener
    range.onItemSelectedListener = listener
    dialog.setOnDismissListener { main.removeCallbacks(tick); revision++ }
    dialog.show()
    tick.run()
}

private fun storageSummary(context: Context, data: BatteryHistory.Storage): String {
    val format = java.text.NumberFormat.getIntegerInstance()
    fun mb(value: Long) = context.getString(R.string.dashboard_sd_mb, format.format(value))
    val time = context.readingTime(data.at)
    val latest = context.getString(R.string.sd_history_latest, mb(data.latest), time)
    val change = data.change ?: return latest + "\n" + context.getString(R.string.sd_history_single)
    val delta = if (change > 0) "+${mb(change)}" else mb(change)
    return latest + "\n\n" + context.getString(R.string.sd_history_range, delta, mb(data.min), mb(data.max))
}
private fun connectionSummary(context: Context, sessions: List<ConnectionSeries.Interval>, end: Long, window: Long): CharSequence {
    val clock = java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM)
    val date = android.text.format.DateFormat.getDateFormat(context)
    fun elapsed(ms: Long) = android.text.format.DateUtils.formatElapsedTime(ms / 1000)
    val total = sessions.sumOf { it.overlap(end - window, end) }
    return android.text.SpannableStringBuilder().apply {
        append(context.getString(R.string.connection_history_total, elapsed(total), sessions.size))
        setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        for (session in sessions) {
            val start = Date(session.start)
            val stop = Date(session.end)
            val day = date.format(start)
            append("\n\n").append(day).append("   ·   ").append(elapsed(session.end - session.start))
            append("\n").append(clock.format(start)).append(" – ")
            if (session.state == ConnectionSeries.State.ACTIVE) {
                append(context.getString(R.string.connection_history_now))
            } else {
                val lastDay = date.format(stop)
                if (lastDay != day) append(lastDay).append(" ")
                append(clock.format(stop))
                if (session.state == ConnectionSeries.State.INTERRUPTED) {
                    append("\n").append(context.getString(R.string.connection_history_interrupted))
                }
            }
        }
    }
}

private class HistoryChart(context: Context, private val connections: Boolean) : View(context) {
    private var intervals = emptyList<ConnectionSeries.Interval>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val axisColor = android.util.TypedValue().let {
        context.theme.resolveAttribute(android.R.attr.textColorSecondary, it, true)
        if (it.resourceId != 0) context.getColorStateList(it.resourceId).defaultColor
        else if (it.data != 0) it.data else 0xff777777.toInt()
    }
    private val traceColor = if ((resources.configuration.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES) 0xff9ec0ff.toInt() else 0xff245db2.toInt()
    private var end = 0L
    private var window = BatterySeries.windows[1]
    private var segments = emptyList<List<BatterySeries.Point>>()
    private val levels = intArrayOf(100, 50, 0)
    private val levelLabels = levels.map { context.getString(R.string.battery_history_percent, it) }
    private var startLabel = ""
    private var endLabel = ""

    fun update(samples: List<List<BatterySeries.Point>>, at: Long, span: Long,
        sessions: List<ConnectionSeries.Interval> = emptyList()) {
        intervals = sessions
        segments = samples
        end = at
        window = span
        val format = if (span >= BatterySeries.windows[3])
            android.text.format.DateFormat.getDateFormat(context)
        else android.text.format.DateFormat.getTimeFormat(context)
        startLabel = format.format(Date(at - span))
        endLabel = format.format(Date(at))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = if (connections) 0f else 39 * density
        val right = width - 8 * density
        val top = 11 * density
        val bottom = height - 30 * density
        if (right <= left || bottom <= top || end == 0L) return
        fun x(t: Long) = left + (right - left) * ((t - (end - window)).toDouble() / window).toFloat()
        fun y(p: Int) = bottom - (bottom - top) * p / 100
        paint.color = axisColor
        paint.textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
        paint.strokeWidth = density
        if (!connections) for (i in levels.indices) {
            val lineY = y(levels[i])
            canvas.drawText(levelLabels[i], 0f, lineY + paint.textSize / 3, paint)
            canvas.drawLine(left, lineY, right, lineY, paint)
        }
        canvas.drawText(startLabel, left, height - 8 * density, paint)
        canvas.drawText(endLabel, right - paint.measureText(endLabel), height - 8 * density, paint)
        if (connections) {
            paint.alpha = 40
            canvas.drawRoundRect(left, top, right, bottom, 4 * density, 4 * density, paint)
            paint.color = traceColor
            for (interval in intervals) {
                val start = x(interval.start).coerceIn(left, right - density)
                val stop = x(interval.end).coerceIn(start + density, right)
                canvas.drawRect(start, top, stop, bottom, paint)
            }
            return
        }
        paint.color = traceColor
        paint.strokeWidth = 2 * density
        segments.forEach { segment ->
            var prev: BatterySeries.Point? = null
            segment.forEach point@{ sample ->
                val level = sample.level ?: return@point
                prev?.let { previous ->
                    previous.level?.let { canvas.drawLine(x(previous.at), y(it), x(sample.at), y(level), paint) }
                }
                canvas.drawCircle(x(sample.at), y(level), 2 * density, paint)
                prev = sample
            }
        }
    }
}
