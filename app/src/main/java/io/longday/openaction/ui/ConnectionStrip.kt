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

/** The state of the remote connection and what the app does with it by itself. A tap opens the details. */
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
    private fun mark(icon: Int) = ImageView(context).apply {
        setImageResource(icon)
        visibility = GONE
    }
    private val connects = mark(R.drawable.ic_auto_connect)
    private val opens = mark(R.drawable.ic_open_at_launch)
    private val arrow = ImageView(context).apply {
        setImageResource(R.drawable.ic_remote_chevron)
        scaleType = ImageView.ScaleType.CENTER
    }
    private val fill = GradientDrawable().apply { cornerRadius = dp(12).toFloat() }
    private var phase: Phase? = null
    private var name: String? = null
    private var autoConnect = false
    private var opensAtLaunch = false
    private var onAir = false

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = RippleDrawable(ColorStateList.valueOf(palette.ripple), fill, null)
        addView(status, LayoutParams(0, dp(48), 1f))
        for (mark in listOf(connects, opens)) addView(mark, LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })
        addView(arrow, LayoutParams(dp(40), dp(48)))
    }

    /** Beside the state, so that its appearance does not move the marks. */
    fun addAction(view: View, params: LayoutParams) = addView(view, 1, params)

    /** [stream] is the phase of this app's own stream, which takes the place of the remote connection. */
    fun bind(state: Phase?, stream: Phase?, cameraName: String, autoConnect: Boolean, opensAtLaunch: Boolean) {
        val next = stream ?: state ?: Phase.STOPPED
        val onAir = stream == Phase.ACTIVE
        if (next == phase && onAir == this.onAir && name == cameraName && autoConnect == this.autoConnect &&
            opensAtLaunch == this.opensAtLaunch) return
        this.onAir = onAir
        this.autoConnect = autoConnect
        this.opensAtLaunch = opensAtLaunch
        phase = next
        name = cameraName
        val ink: Int
        val icon: Int
        when (next) {
            Phase.ACTIVE -> {
                fill.setColor(palette.connected)
                ink = palette.onConnected
                icon = if (onAir) R.drawable.ic_livestream else R.drawable.ic_check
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
        status.setText(if (onAir) R.string.library_on_air else label(next))
        status.setTextColor(ink)
        for (view in listOf(arrow, connects, opens)) view.setColorFilter(ink)
        connects.visibility = if (autoConnect) VISIBLE else GONE
        opens.visibility = if (opensAtLaunch) VISIBLE else GONE
        contentDescription = listOfNotNull(
            status.text,
            R.string.camera_auto_connect.takeIf { autoConnect }?.let(context::getString),
            R.string.camera_open_remote.takeIf { opensAtLaunch }?.let(context::getString),
            "${context.getString(R.string.connection_history_title)}: $cameraName",
        ).joinToString(". ")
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
