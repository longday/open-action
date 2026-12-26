package io.longday.openaction.ui.main

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import io.longday.openaction.R
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.stream.StreamStartup
import io.longday.openaction.stream.StreamStartup.State
import io.longday.openaction.stream.StreamStep
import io.longday.openaction.ui.AppearanceSettings
import java.text.NumberFormat

internal class StreamStartupPanel(context: Context) : LinearLayout(context) {
    private val colors = DashboardPalette.forMode(AppearanceSettings.dark(resources.configuration))
    private val seconds = NumberFormat.getNumberInstance(resources.configuration.locales[0]).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
        isGroupingUsed = false
    }
    private var attempt: StreamStartup? = null
    private var visibleToUser = false
    private val title = cell().apply {
        setTypeface(null, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val rows = mutableMapOf<StreamStep, Row>()
    private val total = Row(R.string.files_total)
    private val note = cell().apply { setText(R.string.stream_step_delivery) }

    init {
        orientation = VERTICAL
        visibility = GONE
        background = GradientDrawable().apply {
            setColor(this@StreamStartupPanel.colors.panel)
            cornerRadius = dp(16).toFloat()
        }
        setPadding(dp(10), dp(6), dp(10), dp(6))
    }

    private fun dp(size: Int) = (size * resources.displayMetrics.density + .5f).toInt()
    private fun cell() = TextView(context).apply {
        textSize = 13f
        setTextColor(colors.muted)
        includeFontPadding = false
        setPadding(dp(3), dp(4), dp(3), dp(4))
    }

    private inner class Row(label: Int) {
        val view = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val name = cell().apply { setText(label) }
        val status = cell().apply { gravity = Gravity.END }
        val time = cell().apply {
            gravity = Gravity.END
            fontFeatureSettings = "tnum"
        }

        init {
            view.addView(name, LayoutParams(0, -2, 1.6f))
            view.addView(status, LayoutParams(0, -2, 1f))
            view.addView(time, LayoutParams(0, -2, .65f))
        }

        fun show(state: State) {
            status.setText(when (state) {
                State.CURRENT -> R.string.files_current
                State.PENDING -> R.string.stream_step_pending
                State.COMPLETE -> R.string.stream_step_done
                State.CANCELLED -> R.string.stream_step_cancelled
                State.FAILED -> R.string.stream_step_failed
            })
            val color = when (state) {
                State.CURRENT -> colors.blue
                State.PENDING -> colors.muted
                State.COMPLETE -> colors.ink
                State.CANCELLED, State.FAILED -> colors.warning
            }
            view.setBackgroundColor(if (state == State.CURRENT) colors.selected else colors.panel)
            name.setTextColor(color)
            status.setTextColor(color)
            time.setTextColor(color)
        }
    }

    private fun build(run: StreamStartup) {
        removeAllViews()
        rows.clear()
        title.text = context.getString(R.string.stream_step_title, run.profileName)
        addView(title)
        for (step in run.steps) {
            val row = Row(when (step) {
                StreamStep.BLUETOOTH -> R.string.files_bluetooth
                StreamStep.PAIRING -> R.string.files_pair
                StreamStep.PREPARATION -> R.string.stream_step_prepare
                StreamStep.WIFI -> R.string.stream_step_wifi
                StreamStep.STABILIZATION -> R.string.rtmp_eis
                StreamStep.CONFIGURATION -> R.string.stream_step_configure
                StreamStep.START_ACK -> R.string.stream_step_ack
            })
            rows[step] = row
            addView(row.view)
        }
        total.name.setTypeface(null, Typeface.BOLD)
        total.time.setTypeface(null, Typeface.BOLD)
        addView(total.view)
        addView(note)
    }

    fun render(stream: RtmpCoordinator, address: String) {
        val run = stream.startupFor(address)
        if (run != null && run !== attempt) build(run)
        attempt = run
        isVisible = run != null
        if (run == null) return
        val now = SystemClock.elapsedRealtime()
        for ((step, row) in rows) {
            row.show(run.stateOf(step))
            row.time.text = run.elapsed(step, now)?.let { seconds.format(it / 1000.0) } ?: "—"
        }
        total.time.text = seconds.format(run.total(now) / 1000.0)
        note.isVisible = run.stateOf(StreamStep.START_ACK) == State.COMPLETE
        scheduleTick()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibleToUser = isVisible
        scheduleTick()
    }

    override fun onDetachedFromWindow() {
        visibleToUser = false
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    private fun scheduleTick() {
        removeCallbacks(tick)
        if (visibleToUser && isAttachedToWindow && attempt?.running == true) postDelayed(tick, 100)
    }

    private val tick = object : Runnable {
        override fun run() {
            val run = attempt ?: return
            if (!visibleToUser || !isAttachedToWindow || !run.running) return
            val now = SystemClock.elapsedRealtime()
            rows.getValue(run.current).time.text = seconds.format(checkNotNull(run.elapsed(run.current, now)) / 1000.0)
            total.time.text = seconds.format(run.total(now) / 1000.0)
            postDelayed(this, 100)
        }
    }
}
