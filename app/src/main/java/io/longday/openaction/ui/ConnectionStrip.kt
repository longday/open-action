package io.longday.openaction.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import io.longday.openaction.R
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.rsdk.GpsSyncState.Phase

/** The state of the remote connection. A tap opens its details. */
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
    private val arrow = ImageView(context).apply {
        setImageResource(R.drawable.ic_remote_chevron)
        scaleType = ImageView.ScaleType.CENTER
    }
    private val fill = GradientDrawable().apply { cornerRadius = dp(12).toFloat() }
    private var phase: Phase? = null
    private var name: String? = null

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = RippleDrawable(ColorStateList.valueOf(palette.ripple), fill, null)
        addView(status, LayoutParams(0, dp(48), 1f))
        addView(arrow, LayoutParams(dp(40), dp(48)))
    }

    /** Between the state and the arrow. */
    fun addAction(view: View, params: LayoutParams) = addView(view, childCount - 1, params)

    fun bind(state: Phase?, cameraName: String) {
        val next = state ?: Phase.STOPPED
        if (next == phase && name == cameraName) return
        phase = next
        name = cameraName
        val ink: Int
        val icon: Int
        when (next) {
            Phase.ACTIVE -> {
                fill.setColor(palette.connected)
                ink = palette.onConnected
                icon = R.drawable.ic_check
            }
            Phase.STARTING, Phase.RECONNECTING -> {
                fill.setColor(palette.selected)
                ink = palette.blue
                icon = R.drawable.ic_retry_connection
            }
            Phase.STOPPED -> {
                fill.setColor(palette.recording)
                ink = palette.warning
                icon = R.drawable.ic_link_off
            }
        }
        status.setText(label(next))
        status.setTextColor(ink)
        arrow.setColorFilter(ink)
        contentDescription = "${status.text}. ${context.getString(R.string.connection_history_title)}: $cameraName"
        val drawable = AppCompatResources.getDrawable(context, icon)?.mutate()
        drawable?.setTint(ink)
        status.setCompoundDrawablesRelativeWithIntrinsicBounds(drawable, null, null, null)
    }

    companion object {
        fun label(phase: Phase): Int = when (phase) {
            Phase.ACTIVE -> R.string.dashboard_camera_connected
            Phase.STARTING -> R.string.gps_notif_connecting
            Phase.RECONNECTING -> R.string.dashboard_reconnecting
            Phase.STOPPED -> R.string.not_connected
        }
    }
}
