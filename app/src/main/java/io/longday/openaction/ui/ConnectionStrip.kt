package io.longday.openaction.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.Chronometer
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import io.longday.openaction.R
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.rsdk.GpsSyncState.Phase

internal class ConnectionStrip(context: Context, private val palette: DashboardPalette) : LinearLayout(context) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private val status = TextView(context).apply {
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        compoundDrawablePadding = dp(8)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(8), 0)
        // Every state takes the same space: a longer label gets smaller, not taller.
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(9, 16, 1, TypedValue.COMPLEX_UNIT_SP)
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val elapsed = Chronometer(context).apply {
        textSize = 15f
        fontFeatureSettings = "tnum"
        setTypeface(typeface, Typeface.BOLD)
    }
    val statistics = ImageButton(context).apply {
        background = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, null)
        setImageResource(R.drawable.ic_connection_history)
        tooltipText = context.getString(R.string.connection_history_title)
    }
    private val fill = GradientDrawable().apply { cornerRadius = dp(12).toFloat() }
    private var phase: Phase? = null
    private var since: Long? = null
    private var name: String? = null

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = fill
        addView(status, LayoutParams(0, dp(48), 1f))
        addView(elapsed, LayoutParams(-2, -2))
        addView(statistics, LayoutParams(dp(48), dp(48)))
    }

    fun bind(state: Phase?, phaseSince: Long, cameraName: String) {
        if (name != cameraName) {
            name = cameraName
            statistics.contentDescription = "${statistics.tooltipText}: $cameraName"
        }
        if (since != phaseSince) {
            since = phaseSince
            elapsed.base = phaseSince
            elapsed.start()
        }
        val next = state ?: Phase.STOPPED
        if (next == phase) return
        phase = next
        val ink: Int
        val icon: Int
        when (next) {
            Phase.ACTIVE -> {
                fill.setColor(palette.connected)
                ink = palette.onConnected
                icon = R.drawable.ic_check
                status.setText(R.string.dashboard_camera_connected)
            }
            Phase.STARTING, Phase.RECONNECTING -> {
                fill.setColor(palette.selected)
                ink = palette.blue
                icon = R.drawable.ic_retry_connection
                status.setText(if (next == Phase.STARTING) R.string.gps_notif_connecting else R.string.dashboard_reconnecting)
            }
            Phase.STOPPED -> {
                fill.setColor(palette.recording)
                ink = palette.warning
                icon = R.drawable.ic_link_off
                status.setText(R.string.not_connected)
            }
        }
        status.setTextColor(ink)
        elapsed.setTextColor(ink)
        statistics.setColorFilter(ink)
        val drawable = AppCompatResources.getDrawable(context, icon)?.mutate()
        drawable?.setTint(ink)
        status.setCompoundDrawablesRelativeWithIntrinsicBounds(drawable, null, null, null)
    }
}
