package io.longday.openaction.ui

import android.content.Context
import android.graphics.Typeface
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.DateUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.Chronometer
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.content.res.AppCompatResources
import io.longday.openaction.R
import io.longday.openaction.core.BatteryHistory
import io.longday.openaction.core.BatterySeries
import io.longday.openaction.core.ChartAxis
import io.longday.openaction.core.ConnectionSeries
import io.longday.openaction.rsdk.GpsSyncState.Phase
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlin.math.abs

/** [window] is the index of the period shown first. */
internal enum class HistoryKind(val title: Int, val window: Int) {
    BATTERY(R.string.battery_history_title, 2),
    STORAGE(R.string.sd_history_title, 3),
    CONNECTIONS(R.string.connection_history_title, 3),
}

internal fun showHistoryDialog(context: Context, sources: List<Pair<String, String>>, selected: String?,
    kind: HistoryKind = HistoryKind.BATTERY, link: HistoryLink? = null) =
    HistoryDialog(context, sources, selected, kind, link).show()

/** The remote connection of the camera whose history is shown. */
internal class HistoryLink(
    val phase: () -> Phase, val onAir: () -> Boolean, val since: () -> Long, val options: List<Option>, val disconnect: () -> Unit,
) {
    /** [set] can refuse, so the switch shows [isOn] afterwards. */
    class Option(val title: Int, val icon: Int, val isOn: () -> Boolean, val set: (Boolean) -> Unit)
}

private class HistoryDialog(
    private val context: Context, private val sources: List<Pair<String, String>>, selected: String?,
    private val kind: HistoryKind, private val link: HistoryLink?,
) {
    private val sheet = PanelSheet(context)
    private val palette = sheet.palette
    private val locale = context.resources.configuration.locales[0]
    private val main = Handler(Looper.getMainLooper())
    private var source = sources.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    private var period = kind.window
    private var revision = 0
    /** The header without a finger on the chart. */
    private var summary: Pair<String, String> = "" to ""

    private val chart = HistoryChart(context, palette)
    private val value = label(30f, palette.ink, true).apply { fontFeatureSettings = "tnum" }
    private val caption = label(13f, palette.muted)
    private val sessions = label(14f, palette.ink).apply {
        fontFeatureSettings = "tnum"
        setLineSpacing(dp(5).toFloat(), 1f)
    }

    private val state = label(16f, palette.ink, true)
    private val elapsed = Chronometer(context).apply {
        textSize = 14f
        setTextColor(palette.muted)
        fontFeatureSettings = "tnum"
    }
    private val disconnect = label(15f, palette.warning, true).apply {
        setText(R.string.remote_disconnect)
        gravity = Gravity.CENTER
        minimumHeight = dp(48)
        setPadding(dp(18), 0, dp(18), 0)
        background = sheet.pressable(palette.recording, 14)
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        setOnClickListener {
            sheet.dialog.dismiss()
            link?.disconnect?.invoke()
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            reload()
            main.postDelayed(this, BatterySeries.INTERVAL)
        }
    }
    private val linkTick = object : Runnable {
        override fun run() {
            showLink()
            main.postDelayed(this, 1000)
        }
    }

    fun show() {
        sheet.title(context.getString(kind.title))
        sheet.content.apply {
            if (sources.size == 1) addView(label(14f, palette.muted).apply { text = sources.single().second })
            else addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(choice(sources.map { it.second to it.second }, source, wide = false) { source = it })
            }, spaced(12))
            if (link != null) addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(state)
                    addView(elapsed)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(disconnect)
            }, spaced(14))
            link?.options?.forEach { option ->
                addView(SwitchCompat(context).apply {
                    setText(option.title)
                    val icon = AppCompatResources.getDrawable(context, option.icon)?.mutate()
                    icon?.setTint(palette.blue)
                    setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
                    compoundDrawablePadding = dp(12)
                    textSize = 15f
                    setTextColor(palette.ink)
                    minimumHeight = dp(48)
                    switchPadding = dp(12)
                    isChecked = option.isOn()
                    setOnCheckedChangeListener { _, on ->
                        if (on != option.isOn()) {
                            option.set(on)
                            isChecked = option.isOn()
                        }
                    }
                }, spaced(4))
            }
            addView(value, spaced(14))
            addView(caption)
            addView(chart, spaced(10))
            val short = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT)
            val full = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE)
            addView(choice(PERIODS.map { short.format(it) to full.format(it) }, period, wide = true) { period = it }, spaced(14))
            addView(sessions.apply { isVisible = false }, spaced(16))
        }
        chart.onPick = { point -> point?.level?.let { header(reading(it) to context.readingTime(point.at)) } ?: header(summary) }
        sheet.dialog.setOnDismissListener { main.removeCallbacks(tick); main.removeCallbacks(linkTick); elapsed.stop(); revision++ }
        sheet.show()
        tick.run()
        if (link != null) linkTick.run()
    }

    private fun showLink() {
        val phase = link?.phase?.invoke() ?: return
        val live = phase != Phase.STOPPED
        val onAir = !live && link.onAir()
        state.setText(if (onAir) R.string.library_on_air else ConnectionStrip.label(phase))
        state.setTextColor(when {
            onAir || phase == Phase.ACTIVE -> palette.onConnected
            live -> palette.blue
            else -> palette.muted
        })
        elapsed.isVisible = live
        disconnect.isVisible = live
        if (live) {
            elapsed.base = link.since()
            elapsed.start()
        } else elapsed.stop()
    }

    private fun reload() {
        val key = sources[source].first
        val window = BatterySeries.windows[period]
        val end = System.currentTimeMillis()
        val request = ++revision
        if (kind == HistoryKind.CONNECTIONS) BatteryHistory.loadConnections(context, key, end, window) { intervals ->
            if (request == revision) showConnections(intervals, end, window)
        } else BatteryHistory.load(context, key, end, window, if (kind == HistoryKind.STORAGE) 0..Int.MAX_VALUE else 0..100) { segments ->
            if (request == revision) showReadings(segments, end, window)
        }
    }

    private fun showReadings(segments: List<List<BatterySeries.Point>>?, end: Long, window: Long) {
        val points = segments.orEmpty()
        val first = points.firstOrNull()?.first()
        val last = points.lastOrNull()?.last()
        val latest = last?.level
        val change = if (latest == null || first?.level == null || first === last) null else latest - first.level
        summary = when {
            latest != null -> reading(latest) to listOfNotNull(context.readingTime(last.at), change?.let {
                context.getString(R.string.chart_change, (if (it > 0) "+" else if (it < 0) "−" else "") + reading(abs(it)))
            }).joinToString(" · ")
            segments != null -> NONE to context.getString(R.string.battery_history_empty)
            else -> NONE to context.getString(if (kind == HistoryKind.STORAGE) R.string.sd_history_unavailable else R.string.battery_history_unavailable)
        }
        header(summary)
        chart.showLine(points, axis(points), end, window)
    }

    private fun axis(points: List<List<BatterySeries.Point>>): List<Pair<Double, String>> {
        if (kind == HistoryKind.BATTERY) return listOf(0, 25, 50, 75, 100).map { it.toDouble() to reading(it) }
        val levels = points.flatMap { segment -> segment.mapNotNull { it.level } }
        if (levels.isEmpty()) return emptyList()
        val number = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
        return ChartAxis.values(levels.min() / GIB, levels.max() / GIB)
            .map { it * GIB to context.getString(R.string.library_sd_gb, number.format(it)) }
    }

    private fun reading(level: Int) =
        if (kind == HistoryKind.STORAGE) context.freeSpace(level.toLong()) else context.getString(R.string.dashboard_percent, level)

    private fun showConnections(intervals: List<ConnectionSeries.Interval>?, end: Long, window: Long) {
        summary = when {
            intervals == null -> NONE to context.getString(R.string.connection_history_error)
            intervals.isEmpty() -> NONE to context.getString(R.string.connection_history_empty)
            else -> DateUtils.formatElapsedTime(intervals.sumOf { it.overlap(end - window, end) } / 1000) to
                context.getString(R.string.connection_history_summary, intervals.size)
        }
        header(summary)
        chart.showBars(intervals.orEmpty(), end, window)
        sessions.isVisible = !intervals.isNullOrEmpty()
        sessions.text = list(intervals.orEmpty())
    }

    /** Newest first, under the day they started. */
    private fun list(intervals: List<ConnectionSeries.Interval>) = SpannableStringBuilder().apply {
        val clock = DateFormat.getTimeInstance(DateFormat.MEDIUM, locale)
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM, locale)
        fun add(text: String, vararg spans: Any) {
            val from = length
            append(text)
            spans.forEach { setSpan(it, from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        var day = ""
        for (session in intervals) {
            val started = date.format(Date(session.start))
            if (started != day) {
                if (day.isNotEmpty()) append("\n\n")
                add(started, StyleSpan(Typeface.BOLD))
                day = started
            }
            append("\n").append(clock.format(Date(session.start))).append(" – ")
            if (session.state == ConnectionSeries.State.ACTIVE) {
                add(context.getString(R.string.connection_history_now), StyleSpan(Typeface.BOLD), ForegroundColorSpan(palette.onConnected))
            } else {
                val ended = date.format(Date(session.end))
                if (ended != started) append(ended).append(" ")
                append(clock.format(Date(session.end)))
            }
            add("  ·  " + DateUtils.formatElapsedTime((session.end - session.start) / 1000), ForegroundColorSpan(palette.muted))
            if (session.state == ConnectionSeries.State.INTERRUPTED) {
                append("\n")
                add(context.getString(R.string.connection_history_interrupted), ForegroundColorSpan(palette.warning))
            }
        }
    }

    private fun header(text: Pair<String, String>) {
        if (value.text.toString() != text.first) value.text = text.first
        if (caption.text.toString() != text.second) caption.text = text.second
    }

    /** One of [labels], each with its spoken form. */
    private fun choice(labels: List<Pair<String, String>>, initial: Int, wide: Boolean, chosen: (Int) -> Unit) = LinearLayout(context).apply {
        background = sheet.shape(palette.background, 14)
        setPadding(dp(3), dp(3), dp(3), dp(3))
        fun select(index: Int) {
            for (i in 0 until childCount) (getChildAt(i) as TextView).apply {
                isSelected = i == index
                background = sheet.pressable(if (isSelected) palette.selected else palette.background, 11)
                setTextColor(if (isSelected) palette.blue else palette.muted)
            }
        }
        labels.forEachIndexed { index, (text, spoken) ->
            addView(label(14f, palette.muted, true).apply {
                this.text = text
                contentDescription = spoken
                gravity = Gravity.CENTER
                minimumHeight = dp(44)
                maxLines = 1
                setPadding(dp(if (wide) 2 else 14), 0, dp(if (wide) 2 else 14), 0)
                setOnClickListener {
                    select(index)
                    chosen(index)
                    reload()
                }
            }, if (wide) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-2, -2))
        }
        select(initial)
    }

    private fun dp(n: Int) = sheet.dp(n)
    private fun spaced(top: Int) = sheet.spaced(top)
    private fun label(size: Float, color: Int, bold: Boolean = false) = sheet.label(size, color, bold)

    private companion object {
        const val NONE = "—"
        const val GIB = 1024.0
        /** In the order of [BatterySeries.windows]. */
        val PERIODS = listOf(Measure(1, MeasureUnit.MINUTE), Measure(5, MeasureUnit.MINUTE), Measure(1, MeasureUnit.HOUR),
            Measure(24, MeasureUnit.HOUR), Measure(7, MeasureUnit.DAY))
    }
}
