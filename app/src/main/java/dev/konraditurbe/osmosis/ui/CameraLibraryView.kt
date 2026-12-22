package dev.konraditurbe.osmosis.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.core.Availability
import dev.konraditurbe.osmosis.core.DashboardPalette
import dev.konraditurbe.osmosis.rsdk.CameraReadings.Field
import dev.konraditurbe.osmosis.rsdk.CameraReadings.Reading
import dev.konraditurbe.osmosis.rsdk.GpsSyncState.Phase
import dev.konraditurbe.osmosis.ui.RemoteDashboardView.Camera
import java.text.NumberFormat
import java.util.Date
import java.util.Locale

/** Null is the live group. Match the precision of the displayed observation times. */
internal fun libraryMeasurements(
    readings: Map<Field, Reading>, phase: Phase?, fresh: Set<Field>,
): Map<Long?, List<Field>> = Field.entries.filter { field ->
    val value = readings[field]?.value ?: return@filter false
    when (field) {
        Field.BATTERY -> (value.toIntOrNull() ?: -1) in 0..100
        Field.SPACE, Field.TIME_LEFT, Field.PHOTOS -> (value.toLongOrNull() ?: -1L) >= 0
        Field.MODE, Field.FORMAT -> value.isNotBlank()
        Field.TEMPERATURE -> value == "1" || value == "2" || value == "3"
    }
}.groupBy { field ->
    if (phase == Phase.ACTIVE && field in fresh) null else readings.getValue(field).at / 60_000
}

internal class CameraLibraryView(context: Context) : LinearLayout(context) {
    enum class Recovery(val title: Int) { RETRY(R.string.library_retry_connection), WAKE(R.string.wake_try) }
    var onRecover: (String, Recovery) -> Unit = { _, _ -> }
    var onRemote: (String) -> Unit = {}
    var onFiles: (String) -> Unit = {}
    var onBattery: (String) -> Unit = {}
    var onStorage: (String) -> Unit = {}
    var onMenu: (String) -> Unit = {}

    private val palette = DashboardPalette.forMode(AppearanceSettings.dark(resources.configuration))
    private val locale = resources.configuration.locales[0]
    private val numbers = NumberFormat.getIntegerInstance(locale)
    private val gigabytes = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
    private val cards = mutableMapOf<String, Card>()
    private var previous: List<Camera> = emptyList()
    private var previousSelection: String? = null

    init { orientation = VERTICAL }

    fun render(rows: List<Camera>, selected: String?) {
        if (previous == rows && previousSelection == selected) return
        previous = rows
        previousSelection = selected
        rows.forEachIndexed { index, row ->
            val card = cards.getOrPut(row.id) { Card(row.id) }
            if (getChildAt(index) !== card.root) {
                if (card.root.parent != null) removeView(card.root)
                addView(card.root, index, LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
            }
            val name = if (rows.any { it.id != row.id && it.label == row.label }) {
                context.getString(R.string.library_camera_number, row.label, index + 1)
            } else row.label
            card.bind(row, name, row.id.equals(selected, ignoreCase = true))
        }
        while (childCount > rows.size) {
            val removed = getChildAt(childCount - 1)
            cards.remove(removed.tag as String)
            removeView(removed)
        }
    }

    private inner class Card(private val address: String) {
        val root = column().apply {
            tag = address
            setPadding(dp(14), dp(10), dp(14), dp(14))
        }
        private val title = label(19f, palette.ink, true).apply { isAccessibilityHeading = true }
        private val status = label(13f, palette.muted)
        private val launch = label(13f, palette.blue, true).apply { setText(R.string.camera_auto_connect) }
        private val menu = button(Color.TRANSPARENT, palette.ink).apply {
            text = "⋮"
            textSize = 24f
            setPadding(0, 0, 0, 0)
            setOnClickListener { onMenu(address) }
        }
        private val battery = Metric(R.string.library_charge, R.string.library_battery_history) { onBattery(address) }
        private val space = Metric(R.string.dashboard_sd_remaining, R.string.library_storage_history) { onStorage(address) }
        private val live = label(15f, palette.ink, true)
        private val history = label(13f, palette.muted)
        private val recovery = button(palette.selected, palette.blue).apply { visibility = GONE }
        private val remote = action(R.string.library_remote, palette.blue, palette.onBlue) { onRemote(address) }
        private val files = action(R.string.library_files, palette.selected, palette.blue) { onFiles(address) }
        private var bound: Camera? = null
        private var name = ""
        private var highlighted = false

        init {
            root.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(column().apply {
                    addView(title)
                    addView(status)
                    addView(launch)
                }, LayoutParams(0, -2, 1f))
                addView(menu, LayoutParams(dp(48), -2))
            })
            root.addView(pair(battery.root, space.root), spaced(10))
            root.addView(live, spaced(8))
            root.addView(history, spaced(6))
            root.addView(recovery, spaced(10))
            root.addView(pair(remote, files), spaced(12))
        }

        fun bind(row: Camera, accessibleName: String, selected: Boolean) {
            val old = bound
            if (old == null || highlighted != selected) {
                highlighted = selected
                root.background = shape(palette.panel, 20).apply {
                    if (selected) setStroke(dp(1), palette.blue)
                }
            }
            if (old == row && name == accessibleName) return
            bound = row
            val renamed = old == null || name != accessibleName || old.label != row.label
            if (renamed) {
                name = accessibleName
                title.text = row.label
                title.contentDescription = name
                menu.contentDescription = context.getString(R.string.camera_menu, name)
                remote.contentDescription = context.getString(R.string.library_open_remote, name)
                files.contentDescription = context.getString(R.string.library_open_files, name)
            }
            if (old?.remembered != row.remembered) {
                menu.visibility = if (row.remembered) VISIBLE else GONE
                root.setOnLongClickListener(if (row.remembered) OnLongClickListener { onMenu(address); true } else null)
                root.isLongClickable = row.remembered
            }
            if (renamed || old == null || old.phase != row.phase || old.freshFields != row.freshFields ||
                !sameReadings(old, row)) {
                showMeasurements(row)
            }
            if (old?.connectOnLaunch != row.connectOnLaunch) {
                launch.visibility = if (row.connectOnLaunch) VISIBLE else GONE
            }
            if (renamed || old.recovery != row.recovery) {
                val action = row.recovery
                recovery.visibility = if (action == null) GONE else VISIBLE
                if (action != null) {
                    recovery.setText(action.title)
                    recovery.contentDescription = "${recovery.text}: $name"
                    recovery.setOnClickListener { onRecover(address, action) }
                }
            }
            if (old != null && old.phase == row.phase && old.remembered == row.remembered &&
                old.availability == row.availability && old.compatible == row.compatible && old.recovery == row.recovery) return
            val state = when {
                row.phase == Phase.ACTIVE -> R.string.dashboard_camera_connected
                row.phase == Phase.RECONNECTING -> R.string.dashboard_reconnecting
                row.phase == Phase.STARTING -> R.string.gps_notif_connecting
                row.recovery != null -> R.string.library_launch_failed
                !row.remembered -> R.string.dashboard_nearby
                else -> row.availability.label() ?: R.string.dashboard_saved
            }
            val subtitle = context.getString(state)
            val message = if (row.compatible) subtitle else "$subtitle · ${context.getString(R.string.dashboard_unsupported)}"
            if (status.text != message) {
                status.text = message
                val color = when {
                    row.phase == Phase.ACTIVE -> palette.blue
                    row.phase == Phase.STARTING || row.phase == Phase.RECONNECTING -> palette.warning
                    row.recovery != null -> palette.warning
                    row.availability == Availability.IN_RANGE -> palette.blue
                    else -> palette.muted
                }
                val dot = shape(color, 4).apply { setSize(dp(8), dp(8)) }
                status.compoundDrawablePadding = dp(6)
                status.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
            }
        }

        // Keep the latest sample in bound, but live timestamps alone don't change the card.
        private fun sameReadings(old: Camera, row: Camera): Boolean {
            if (old.readings.size != row.readings.size) return false
            for ((field, reading) in row.readings) {
                val previous = old.readings[field] ?: return false
                if (previous.value != reading.value) return false
                if (row.phase == Phase.ACTIVE && field in row.freshFields) continue
                if (previous.at / 60_000 != reading.at / 60_000) return false
            }
            return true
        }

        private fun showMeasurements(row: Camera) {
            val groups = libraryMeasurements(row.readings, row.phase, row.freshFields)
            val current = groups[null].orEmpty()
            val charge = row.readings[Field.BATTERY]?.value?.toIntOrNull()?.takeIf { it in 0..100 }
                ?.let { context.getString(R.string.dashboard_percent, it) }
            val free = row.readings[Field.SPACE]?.value?.toLongOrNull()?.takeIf { it >= 0 }?.let { mb ->
                if (mb < 1024) context.getString(R.string.dashboard_sd_mb, numbers.format(mb))
                else context.getString(R.string.library_sd_gb, gigabytes.format(mb / 1024.0))
            }
            battery.bind(name, charge, Field.BATTERY in current)
            space.bind(name, free, Field.SPACE in current)
            live.show(current.filterNot { it == Field.BATTERY || it == Field.SPACE }
                .joinToString(" · ") { detail(it, row.readings.getValue(it).value) })
            val minutes = groups.keys.filterNotNull().sortedDescending()
            history.show(when {
                groups.isEmpty() -> context.getString(R.string.camera_no_data)
                minutes.isEmpty() -> ""
                else -> {
                    val date = DateFormat.getDateFormat(context)
                    val time = DateFormat.getTimeFormat(context)
                    val heading = context.getString(R.string.camera_history)
                    minutes.joinToString("\n", prefix = "$heading · ") { minute ->
                        val at = Date(minute * 60_000)
                        val fields = groups.getValue(minute).joinToString(" · ") { detail(it, row.readings.getValue(it).value) }
                        "${date.format(at)} ${time.format(at)} — $fields"
                    }
                }
            })
        }
    }

    private inner class Metric(title: Int, private val description: Int, click: () -> Unit) {
        private val number = label(24f, palette.ink, true).apply { fontFeatureSettings = "tnum" }
        val root = column().apply {
            background = ripple(palette.background)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            minimumHeight = dp(64)
            isFocusable = true
            setOnClickListener { click() }
            addView(label(13f, palette.muted, true).apply {
                setText(title)
                chevron(palette.blue)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            number.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(number)
        }

        fun bind(name: String, value: String?, fresh: Boolean) {
            val display = value ?: context.getString(R.string.dashboard_unavailable)
            if (number.text != display) number.text = display
            val color = if (fresh) palette.ink else palette.muted
            if (number.currentTextColor != color) number.setTextColor(color)
            val reading = when {
                value == null -> context.getString(R.string.camera_no_data)
                fresh -> value
                else -> context.getString(R.string.library_previous, value)
            }
            root.contentDescription = context.getString(description, name, reading)
        }
    }

    private fun detail(field: Field, value: String): String = when (field) {
        Field.BATTERY -> context.getString(R.string.library_charge)
        Field.SPACE -> context.getString(R.string.dashboard_sd_remaining)
        Field.MODE -> mode(value)
        Field.FORMAT -> value
        Field.PHOTOS -> context.getString(R.string.dashboard_photos_remaining, numbers.format(value.toLong()))
        Field.TIME_LEFT -> value.toLong().let {
            val duration = String.format(locale, "%d:%02d:%02d", it / 3600, it / 60 % 60, it % 60)
            context.getString(R.string.dashboard_time_remaining, duration)
        }
        Field.TEMPERATURE -> context.getString(when (value) {
            "1" -> R.string.dashboard_temp_warning
            "2" -> R.string.dashboard_temp_block
            else -> R.string.dashboard_temp_shutdown
        })
    }

    private fun mode(value: String): String {
        val resource = when (value.lowercase(Locale.ROOT)) {
            "video" -> R.string.dashboard_mode_video
            "photo" -> R.string.dashboard_mode_photo
            "slow motion" -> R.string.dashboard_mode_slow
            "timelapse" -> R.string.dashboard_mode_timelapse
            "hyperlapse" -> R.string.dashboard_mode_hyperlapse
            "supernight" -> R.string.dashboard_mode_supernight
            "live" -> R.string.library_live
            "uvc live" -> R.string.library_uvc_live
            "tracking" -> R.string.library_tracking
            "pano video" -> R.string.dashboard_mode_pano_video
            "pano photo" -> R.string.dashboard_mode_pano_photo
            "selfie" -> R.string.dashboard_mode_selfie
            "boost video" -> R.string.dashboard_mode_boost
            "vortex" -> R.string.dashboard_mode_vortex
            "360 supernight" -> R.string.dashboard_mode_pano_night
            "single lens supernight" -> R.string.dashboard_mode_single_night
            else -> return value
        }
        return context.getString(resource)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun spaced(top: Int) = LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }
    private fun pair(first: View, second: View) = LinearLayout(context).apply {
        isBaselineAligned = false
        if (resources.configuration.screenWidthDp < 340 && resources.configuration.fontScale >= 1.3f) {
            orientation = VERTICAL
            addView(first, LayoutParams(-1, -2))
            addView(second, spaced(8))
        } else {
            addView(first, LayoutParams(0, -1, 1f).apply { marginEnd = dp(4) })
            addView(second, LayoutParams(0, -1, 1f).apply { marginStart = dp(4) })
        }
    }
    private fun label(size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun TextView.show(message: String) {
        visibility = if (message.isEmpty()) GONE else VISIBLE
        if (text != message) text = message
    }
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }
    private fun ripple(color: Int) = RippleDrawable(ColorStateList.valueOf(palette.ripple), shape(color, 14), null)
    private fun TextView.chevron(color: Int) {
        val arrow = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, R.drawable.ic_remote_chevron)?.mutate()
        arrow?.setTint(color)
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null)
    }
    private fun button(fill: Int, ink: Int) = Button(context).apply {
        backgroundTintList = null
        background = ripple(fill)
        minimumHeight = dp(48)
        isAllCaps = false
        isSingleLine = false
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(8), dp(8), dp(8))
        textSize = 16f
        setTextColor(ink)
        setTypeface(typeface, Typeface.BOLD)
    }
    private fun action(title: Int, fill: Int, ink: Int, click: () -> Unit) = button(fill, ink).apply {
        setText(title)
        chevron(ink)
        setOnClickListener { click() }
    }
}
