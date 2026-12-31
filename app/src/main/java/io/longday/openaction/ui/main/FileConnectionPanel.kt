package io.longday.openaction.ui.main

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.longday.openaction.R
import io.longday.openaction.cameraPrefs
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.core.FileConnectionHistory
import io.longday.openaction.core.FileConnectionTiming
import io.longday.openaction.core.FileStep
import io.longday.openaction.core.StepTimes
import io.longday.openaction.ui.AppearanceSettings
import io.longday.openaction.ui.dp
import io.longday.openaction.ui.rounded
import java.text.NumberFormat

internal class FileConnectionPanel(private val host: MainHost) {
    private val context = host.activity
    private val scroll = context.requireViewById<ScrollView>(R.id.connectionSteps)
    private val prefs = context.cameraPrefs
    private val palette = DashboardPalette.forMode(AppearanceSettings.dark(context.resources.configuration))
    private val number = NumberFormat.getNumberInstance(context.resources.configuration.locales[0]).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
        isGroupingUsed = false
    }
    private val rows = mutableMapOf<FileStep, Row>()
    private var attempt: FileConnectionTiming? = null
    private var history: Map<FileStep, StepTimes> = emptyMap()
    /** Whether the attempt opens the camera for an export, which also reads the full list. */
    var exports: () -> Boolean = { false }
    val running get() = attempt != null
    val searching get() = attempt?.current == FileStep.SEARCH

    private fun dp(size: Int) = context.dp(size)
    private fun duration(ms: Long?) = if (ms == null) "—" else number.format(ms / 1000.0)
    private fun line() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), 0, dp(8), 0)
    }
    private val highlight = context.rounded(palette.selected, 10)
    private fun indicator(color: Int) = LinearProgressIndicator(context).apply {
        trackThickness = dp(5)
        trackCornerRadius = dp(3)
        trackColor = palette.ripple
        setIndicatorColor(color)
    }
    private val progress = indicator(palette.onConnected)
    private val stepProgress = indicator(palette.blue)
    private val stepTitle = TextView(context)

    private fun LinearLayout.cell(label: Int? = null, weight: Float = 1f, bold: Boolean = false) = TextView(context).also {
        it.gravity = if (weight > 1f) Gravity.START else Gravity.END
        it.textSize = if (bold) 12f else 13f
        it.setTextColor(palette.muted)
        it.includeFontPadding = false
        it.setPadding(dp(2), dp(4), dp(2), dp(4))
        if (label != null) it.setText(label) else it.fontFeatureSettings = "tnum"
        if (bold) it.setTypeface(null, Typeface.BOLD)
        if (weight == 1f) {
            it.maxLines = 1
            it.setAutoSizeTextTypeUniformWithConfiguration(10, if (bold) 12 else 13, 1, TypedValue.COMPLEX_UNIT_SP)
        }
        addView(it, LinearLayout.LayoutParams(0, -2, weight))
    }

    private inner class Row(step: FileStep, label: Int) {
        val view = line().apply { minimumHeight = dp(37) }
        val box = CheckBox(context).apply {
            isClickable = false
            isFocusable = false
            buttonTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(palette.onConnected, palette.muted))
            scaleX = .86f
            scaleY = .86f
        }
        val spinner = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
            indeterminateTintList = ColorStateList.valueOf(palette.blue)
        }
        init {
            view.addView(FrameLayout(context).apply {
                addView(box, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
                addView(spinner, FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER))
            }, dp(28), dp(28))
        }
        val title = view.cell(label, 1.9f)
        val current = view.cell()
        val last = view.cell()
        val average = view.cell()

        init {
            if (step == FileStep.TOTAL) {
                title.setTypeface(null, Typeface.BOLD)
                current.setTypeface(null, Typeface.BOLD)
                view.minimumHeight = dp(41)
            }
        }
    }

    private fun build() {
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = context.rounded(palette.panel, 16)
            setPadding(dp(4), dp(4), dp(4), dp(2))
        }
        fun separator() = content.addView(View(context).apply { setBackgroundColor(palette.ripple) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { setMargins(dp(10), dp(3), dp(10), dp(3)) })
        content.addView(line().apply {
            minimumHeight = dp(32)
            addView(View(context), dp(28), 1)
            cell(R.string.files_step_seconds, 1.9f, true)
            cell(R.string.files_current, bold = true)
            cell(R.string.files_last, bold = true)
            cell(R.string.files_average, bold = true)
        })
        for (step in FileStep.entries) {
            val label = when (step) {
                FileStep.SEARCH -> R.string.files_find
                FileStep.BLUETOOTH -> R.string.files_bluetooth
                FileStep.PAIR -> R.string.files_pair
                FileStep.ACCESS_POINT -> R.string.files_ap
                FileStep.WIFI -> R.string.files_wifi
                FileStep.CHANNEL -> R.string.files_channel
                FileStep.FILES -> R.string.files_list
                FileStep.LISTING -> R.string.files_full_list
                FileStep.TOTAL -> R.string.files_total
            }
            if (step == FileStep.SEARCH || step == FileStep.TOTAL) separator()
            val row = Row(step, label)
            content.addView(row.view)
            rows[step] = row
        }
        fun addIndicator(title: TextView, bar: LinearProgressIndicator, color: Int) {
            title.setTextColor(color)
            title.setTypeface(null, Typeface.BOLD)
            title.textSize = 12f
            title.setPadding(dp(10), dp(4), dp(10), dp(4))
            content.addView(title)
            content.addView(bar, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(10), 0, dp(10), dp(8))
            })
        }
        addIndicator(stepTitle, stepProgress, palette.blue)
        addIndicator(TextView(context).apply { setText(R.string.files_total) }, progress, palette.onConnected)
        scroll.addView(content)
    }

    fun begin(address: String, first: FileStep) {
        val now = SystemClock.elapsedRealtime()
        if (searching && first == FileStep.BLUETOOTH && attempt?.address.equals(address, true)) {
            advance(first)
            return
        }
        if (rows.isEmpty()) build()
        val export = exports()
        attempt = FileConnectionTiming(address, first, now, if (export) FileStep.LISTING else FileStep.FILES)
        history = FileConnectionHistory.load(prefs, address, export)
        for ((step, row) in rows) {
            row.last.text = duration(history[step]?.last)
            row.average.text = duration(history[step]?.average)
        }
        scroll.isVisible = true
        scroll.scrollTo(0, 0)
        render()
    }

    fun advance(step: FileStep) {
        val run = attempt ?: return
        if (step <= run.current) return
        run.advance(step, SystemClock.elapsedRealtime())
        render()
    }

    /** [checked] of [all] files in the current step. */
    fun count(checked: Int, all: Int) {
        val run = attempt ?: return
        if (all == 0) return
        run.share = checked.toFloat() / all
        stepTitle.text = context.getString(R.string.files_counted, rows.getValue(run.current).title.text, checked, all)
    }

    private fun render() {
        val run = attempt ?: return
        val now = SystemClock.elapsedRealtime()
        for ((step, row) in rows) {
            val active = step == run.current
            val time = run.elapsed(step, now)
            row.view.isVisible = (step >= run.current || time != null) && (step <= run.last || step == FileStep.TOTAL)
            row.spinner.isVisible = active
            row.box.visibility = if (active || step == FileStep.TOTAL) View.INVISIBLE else View.VISIBLE
            row.box.isChecked = step < run.current && time != null
            row.box.alpha = if (row.box.isChecked) 1f else .45f
            row.box.jumpDrawablesToCurrentState()
            row.view.background = if (active) highlight else null
            row.title.setTextColor(when {
                active -> palette.blue
                step > run.current && step != FileStep.TOTAL -> palette.muted
                else -> palette.ink
            })
            row.current.setTextColor(if (active || step == FileStep.TOTAL) palette.blue else palette.ink)
            row.current.text = duration(time)
        }
        stepTitle.text = rows.getValue(run.current).title.text
        stepProgress.contentDescription = stepTitle.text
        progress.contentDescription = rows.getValue(FileStep.TOTAL).title.text
        updateIndicators(run, now)
        host.main.removeCallbacks(tick)
        host.main.postDelayed(tick, 100)
    }

    private fun updateIndicators(run: FileConnectionTiming, now: Long) {
        val percent = run.stepProgress(now, history)
        if (stepProgress.isIndeterminate != (percent == null)) stepProgress.isIndeterminate = percent == null
        if (percent != null) stepProgress.setProgressCompat(percent, false)
        progress.setProgressCompat(run.progress(now, history), false)
    }

    private val tick = object : Runnable {
        override fun run() {
            val run = attempt ?: return
            val now = SystemClock.elapsedRealtime()
            rows.getValue(run.current).current.text = duration(run.elapsed(run.current, now))
            rows.getValue(FileStep.TOTAL).current.text = duration(run.elapsed(FileStep.TOTAL, now))
            updateIndicators(run, now)
            host.main.postDelayed(this, 100)
        }
    }

    fun finish(success: Boolean) {
        val run = attempt ?: return
        host.main.removeCallbacks(tick)
        if (success && run.current >= FileStep.FILES) {
            progress.setProgressCompat(100, false)
            FileConnectionHistory.save(prefs, run.address, run.last == FileStep.LISTING, run.result(SystemClock.elapsedRealtime(), history))
        }
        attempt = null
        scroll.isVisible = false
    }
}
