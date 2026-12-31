package io.longday.openaction.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import io.longday.openaction.core.BatterySeries.Point
import io.longday.openaction.core.ChartAxis
import io.longday.openaction.core.ConnectionSeries.Interval
import io.longday.openaction.core.DashboardPalette
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.TimeZone
import kotlin.math.abs

/** Draws measurements as a line, or connections as bars: one row, or one per day for several days. */
@SuppressLint("ViewConstructor")
internal class HistoryChart(context: Context, private val palette: DashboardPalette) : View(context) {
    /** The measurement under the finger, null after it is lifted. */
    var onPick: (Point?) -> Unit = {}

    private class Bar(val row: Int, val from: Float, val to: Float)

    private val density = resources.displayMetrics.density
    private val locale = resources.configuration.locales[0]
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.muted
        fontFeatureSettings = "tnum"
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
    }
    private val grid = Paint().apply { color = palette.muted; alpha = 45; strokeWidth = density }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.blue
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val gap = Paint(line).apply { strokeWidth = density; alpha = 90 }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Path()
    private val area = Path()

    private var segments = emptyList<List<Point>>()
    private var values = emptyList<Pair<Double, String>>()
    private var bars: List<Bar>? = null
    private var rows = emptyList<String>()
    private var times = emptyList<Pair<Float, String>>()
    private var start = 0L
    private var window = 1L
    private var picked: Point? = null

    private val rowHeight get() = (if (rows.size > 1) 20 else 44) * density
    private val rowGap = 6 * density
    private val top = 10 * density
    private val footer get() = text.textSize + 10 * density

    private fun span(end: Long, length: Long) {
        start = end - length
        window = length
        val step = ChartAxis.step(length)
        val format = when {
            step < 60_000 -> SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "Hms" else "hms"), locale)
            step < 86_400_000 -> DateFormat.getTimeFormat(context)
            else -> SimpleDateFormat("EEE", locale)
        }
        times = ChartAxis.times(start, end, step, TimeZone.getDefault().getOffset(end).toLong())
            .map { (it - start).toFloat() / length to format.format(Date(it)) }
    }

    /** [axis] holds the grid values from the lowest, with their labels, in the unit of the points. */
    fun showLine(points: List<List<Point>>, axis: List<Pair<Double, String>>, end: Long, length: Long) {
        span(end, length)
        segments = points
        values = axis
        bars = null
        picked = picked?.let { old -> points.flatten().minByOrNull { abs(it.at - old.at) } }
        requestLayout()
        invalidate()
    }

    fun showBars(intervals: List<Interval>, end: Long, length: Long) {
        span(end, length)
        val step = ChartAxis.step(length)
        if (step < DAY) {
            rows = listOf("")
            bars = intervals.map { Bar(0, share(it.start), share(it.end)) }
        } else {
            val zone = ZoneId.systemDefault()
            val first = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
            val last = Instant.ofEpochMilli(end).atZone(zone).toLocalDate()
            val days = generateSequence(first) { it.plusDays(1) }.takeWhile { it <= last }.toList()
            val name = SimpleDateFormat("EEE d", locale)
            val starts = (days + last.plusDays(1)).map { it.atStartOfDay(zone).toInstant().toEpochMilli() }
            rows = days.indices.map { name.format(Date(starts[it])) }
            bars = days.indices.flatMap { day ->
                val from = starts[day]
                val until = starts[day + 1]
                intervals.filter { it.end > from && it.start < until }.map {
                    Bar(day, ((it.start - from).toFloat() / (until - from)).coerceIn(0f, 1f), ((it.end - from).toFloat() / (until - from)).coerceIn(0f, 1f))
                }
            }
            val hour = DateFormat.getTimeFormat(context)
            times = (0..4).map { it / 4f to hour.format(Date(starts[0] + it * DAY / 4)) }
        }
        requestLayout()
        invalidate()
    }

    private fun share(at: Long) = ((at - start).toFloat() / window).coerceIn(0f, 1f)

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val content = if (bars == null) 190 * density else top + rows.size * (rowHeight + rowGap) + footer
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthSpec), content.toInt())
    }

    private val gutter get() = (if (bars == null) values.map { it.second } else rows)
        .maxOfOrNull(text::measureText)?.let { if (it == 0f) 0f else it + 8 * density } ?: 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = gutter
        val right = width - 6 * density
        if (right <= left || window <= 1) return
        val current = bars
        val bottom = height - footer
        if (current == null) drawLine(canvas, left, right, bottom) else drawBars(canvas, current, left, right)
        var free = Float.NEGATIVE_INFINITY
        for ((position, label) in times) {
            val wide = text.measureText(label)
            val x = (left + (right - left) * position - wide / 2).coerceIn(0f, width - wide)
            // Large fonts leave no room for every label.
            if (x < free) continue
            canvas.drawText(label, x, height - 2 * density, text)
            free = x + wide + 6 * density
        }
    }

    private fun drawBars(canvas: Canvas, bars: List<Bar>, left: Float, right: Float) {
        val radius = 5 * density
        fun y(row: Int) = top + row * (rowHeight + rowGap)
        solid.color = palette.background
        rows.forEachIndexed { index, label ->
            canvas.drawRoundRect(left, y(index), right, y(index) + rowHeight, radius, radius, solid)
            canvas.drawText(label, 0f, y(index) + rowHeight / 2 + text.textSize / 3, text)
        }
        for ((position, _) in times) {
            val x = left + (right - left) * position
            canvas.drawLine(x, top, x, y(rows.size) - rowGap, grid)
        }
        solid.color = palette.onConnected
        for (bar in bars) {
            val from = (left + (right - left) * bar.from).coerceAtMost(right - 2 * density)
            // A short connection stays visible.
            val to = maxOf(left + (right - left) * bar.to, from + 2 * density)
            val round = minOf(radius, (to - from) / 2)
            canvas.drawRoundRect(from, y(bar.row), to, y(bar.row) + rowHeight, round, round, solid)
        }
    }

    private fun drawLine(canvas: Canvas, left: Float, right: Float, bottom: Float) {
        if (values.size < 2) return
        val low = values.first().first
        val high = values.last().first
        fun x(at: Long) = left + (right - left) * share(at)
        fun y(value: Double) = (bottom - (bottom - top) * (value - low) / (high - low)).toFloat()
        for ((value, label) in values) {
            canvas.drawLine(left, y(value), right, y(value), grid)
            canvas.drawText(label, 0f, y(value) + text.textSize / 3, text)
        }
        fill.shader = LinearGradient(0f, top, 0f, bottom, palette.blue and 0xffffff or (0x55 shl 24), palette.blue and 0xffffff, Shader.TileMode.CLAMP)
        var previous: Point? = null
        for (segment in segments) {
            val first = segment.first()
            val last = segment.last()
            // Nothing was measured in between, so the link is only a hint.
            previous?.let { canvas.drawLine(x(it.at), y(it.value), x(first.at), y(first.value), gap) }
            previous = last
            if (segment.size == 1) {
                solid.color = palette.blue
                canvas.drawCircle(x(first.at), y(first.value), 2 * density, solid)
                continue
            }
            stroke.rewind()
            segment.forEachIndexed { index, point ->
                if (index == 0) stroke.moveTo(x(point.at), y(point.value)) else stroke.lineTo(x(point.at), y(point.value))
            }
            area.set(stroke)
            area.lineTo(x(last.at), bottom)
            area.lineTo(x(first.at), bottom)
            area.close()
            canvas.drawPath(area, fill)
            canvas.drawPath(stroke, line)
        }
        val point = picked ?: previous ?: return
        if (picked != null) canvas.drawLine(x(point.at), top, x(point.at), bottom, line.apply { strokeWidth = density })
        line.strokeWidth = 2.5f * density
        solid.color = palette.panel
        canvas.drawCircle(x(point.at), y(point.value), 6 * density, solid)
        solid.color = palette.blue
        canvas.drawCircle(x(point.at), y(point.value), 4 * density, solid)
    }

    private val Point.value get() = (level ?: 0).toDouble()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bars != null || segments.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                // Otherwise the sheet would follow the finger.
                parent.requestDisallowInterceptTouchEvent(true)
                val left = gutter
                val at = start + (window * ((event.x - left) / (width - 6 * density - left))).toLong()
                val near = segments.minOf { segment -> segment.minOf { abs(it.at - at) } }
                pick(segments.firstNotNullOf { segment -> segment.firstOrNull { abs(it.at - at) == near } })
            }
            MotionEvent.ACTION_UP -> { performClick(); pick(null) }
            MotionEvent.ACTION_CANCEL -> pick(null)
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun pick(point: Point?) {
        if (picked == point) return
        picked = point
        onPick(point)
        invalidate()
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
