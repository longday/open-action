package io.longday.openaction.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.longday.openaction.R
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import io.longday.openaction.core.Availability
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.rsdk.CameraReadings.Field
import io.longday.openaction.rsdk.CameraReadings.Reading
import io.longday.openaction.rsdk.GpsSyncState.Phase
import io.longday.openaction.ui.RemoteDashboardView.Camera
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

internal fun Context.readingTime(at: Long, today: LocalDate = LocalDate.now()): String {
    val date = Date(at)
    val time = DateFormat.getTimeFormat(this).format(date)
    return if (date.toInstant().atZone(ZoneId.systemDefault()).toLocalDate() == today) time
        else "${DateFormat.getDateFormat(this).format(date)} $time"
}

/** Free space in the units of the camera's own screen. */
internal fun Context.freeSpace(mb: Long): String {
    val number = NumberFormat.getNumberInstance(resources.configuration.locales[0]).apply { maximumFractionDigits = 1 }
    return if (mb < 1024) getString(R.string.dashboard_sd_mb, number.format(mb)) else getString(R.string.library_sd_gb, number.format(mb / 1024.0))
}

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

// Session state changes independently of the library's camera snapshots.
internal class LibraryStreamAction(private val address: String) {
    var visible = false
        private set
    var status: String? = null
        private set

    fun update(supportsStream: (String) -> Boolean, streamStatus: (String) -> String?): Boolean {
        val supported = supportsStream(address)
        val current = if (supported) streamStatus(address) else null
        if (visible == supported && status == current) return false
        visible = supported
        status = current
        return true
    }
}

internal class CameraLibraryView(context: Context, private val today: () -> LocalDate) : LinearLayout(context) {
    constructor(context: Context) : this(context, { LocalDate.now() })
    enum class Recovery { RETRY, WAKE }
    var onRecover: (String, Recovery) -> Unit = { _, _ -> }
    var onRemote: (String) -> Unit = {}
    var onFiles: (String) -> Unit = {}
    var onStream: (String) -> Unit = {}
    var streamStatus: (String) -> String? = { null }
    var supportsStream: (String) -> Boolean = { false }
    var streamLive: (String) -> Boolean = { false }
    var onExport: (String) -> Unit = {}
    /** Files of a camera that also exports: the owner chooses between both. */
    var onChooseFiles: (address: String, name: String) -> Unit = { _, _ -> }
    var onBattery: (String) -> Unit = {}
    var onStorage: (String) -> Unit = {}
    var onConnections: (String) -> Unit = {}
    var onMenu: (String) -> Unit = {}

    private val palette = DashboardPalette.forMode(AppearanceSettings.dark(resources.configuration))
    private val locale = resources.configuration.locales[0]
    private val numbers = NumberFormat.getIntegerInstance(locale)
    private val cards = mutableMapOf<String, Card>()
    private var previous: List<Camera> = emptyList()
    private var previousSelection: String? = null

    private var renderedDay = today()
    private val dateChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // A time zone change can also move a reading to a different day.
            refreshDates()
        }
    }

    init { orientation = VERTICAL }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ContextCompat.registerReceiver(context, dateChanges, IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        if (renderedDay != today()) refreshDates()
    }

    override fun onDetachedFromWindow() {
        context.unregisterReceiver(dateChanges)
        super.onDetachedFromWindow()
    }

    private fun refreshDates() {
        renderedDay = today()
        cards.values.forEach { it.refreshDates() }
    }

    val exports get() = cards.values.any { it.exports }

    /** Shows a run in the card of [camera], if it has one. An unknown camera can only be the single one that exports. */
    fun placeExport(details: View, camera: String?): Boolean {
        val able = cards.values.filter { it.exports }
        val card = if (camera == null) able.singleOrNull() else able.firstOrNull { it.root.tag.toString().equals(camera, true) }
        if (card != null && details.parent !== card.export) {
            (details.parent as? ViewGroup)?.removeView(details)
            card.export.addView(details)
        }
        cards.values.forEach { it.export.visibility = if (it === card && details.visibility == VISIBLE) VISIBLE else GONE }
        return card != null
    }

    fun render(rows: List<Camera>, selected: String?) {
        if (renderedDay != today()) refreshDates()
        if (previous == rows && previousSelection == selected) {
            cards.values.forEach { it.bindStream() }
            return
        }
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
            card.bindStream()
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
        private val lastConnection = timeLabel()
        private val clock = timeLabel()
        private val statusRow = ConnectionStrip(context, palette).apply {
            setOnClickListener { onConnections(address) }
        }
        private val detail = label(13f, palette.muted).apply {
            // TalkBack reads this line with the camera name.
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val launch = ImageView(context).apply {
            setImageResource(R.drawable.ic_auto_connect)
            setColorFilter(palette.blue)
            tooltipText = context.getString(R.string.camera_auto_connect)
        }
        private val live = ImageView(context).apply {
            setImageResource(R.drawable.ic_livestream)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            visibility = GONE
        }
        private val menu = button(Color.TRANSPARENT, palette.ink).apply {
            text = "⋮"
            textSize = 24f
            setPadding(0, 0, 0, 0)
            setOnClickListener { onMenu(address) }
        }
        private val battery = Metric(R.string.library_charge, R.string.library_battery_history) { onBattery(address) }
        private val space = Metric(R.string.dashboard_sd_remaining, R.string.library_storage_history) { onStorage(address) }
        private val readings = column()
        private var layoutGroups: Map<Long?, List<Field>> = emptyMap()
        private val fields = mutableMapOf<Field, TextView>()
        private val retry = ImageButton(context).apply {
            background = ripple(Color.TRANSPARENT)
            setImageResource(R.drawable.ic_retry_connection)
            setColorFilter(palette.warning)
            setOnClickListener { onRecover(address, Recovery.RETRY) }
        }
        private val wake = ImageButton(context).apply {
            background = ripple(Color.TRANSPARENT)
            setImageResource(R.drawable.ic_wake)
            setColorFilter(palette.warning)
            tooltipText = context.getString(R.string.wake_try)
            setOnClickListener { onRecover(address, Recovery.WAKE) }
        }
        private val recording = ImageView(context).apply {
            setImageResource(R.drawable.ic_recording)
            setColorFilter(palette.shutter)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            visibility = GONE
            tooltipText = context.getString(R.string.remote_recording)
        }
        private val remote = action(R.string.library_remote, palette.blue, palette.onBlue) { onRemote(address) }
        private val files = action(R.string.library_files, palette.selected, palette.blue) {
            if (exports) onChooseFiles(address, bound?.label.orEmpty()) else onFiles(address)
        }
        private val streamAction = LibraryStreamAction(address)
        private val stream = action(R.string.rtmp_tile, palette.selected, palette.blue) { onStream(address) }.apply {
            visibility = GONE
        }
        private val streamState = button(palette.selected, palette.blue).apply {
            visibility = GONE
            chevron(palette.blue)
            setOnClickListener { onStream(address) }
        }
        val export = column().apply {
            background = shape(palette.background, 14)
            visibility = GONE
        }
        private val exportTitle = button(Color.TRANSPARENT, palette.ink).apply {
            setText(R.string.export_title)
            chevron(palette.blue)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener { onExport(address) }
        }
        val exports get() = bound?.exports == true
        private var bound: Camera? = null
        private var name = ""
        private var highlighted = false

        init {
            root.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(column().apply {
                    addView(title)
                    addView(lastConnection)
                    addView(clock)
                }, LayoutParams(0, -2, 1f))
                addView(recording, LayoutParams(dp(32), dp(48)))
                addView(live, LayoutParams(dp(32), dp(48)))
                addView(launch, LayoutParams(dp(32), dp(48)))
                addView(menu, LayoutParams(dp(48), -2))
            })
            statusRow.addAction(FrameLayout(context).apply {
                addView(retry, FrameLayout.LayoutParams(dp(48), -1))
                addView(wake, FrameLayout.LayoutParams(dp(48), -1))
            }, LayoutParams(-2, dp(48)))
            root.addView(statusRow, spaced(4))
            root.addView(detail, spaced(6))
            root.addView(pair(battery.root, space.root), spaced(10))
            root.addView(readings)
            root.addView(streamState, spaced(10))
            root.addView(LinearLayout(context).apply {
                isBaselineAligned = false
                addView(column().apply {
                    addView(files, LayoutParams(-1, -2, 1f))
                    addView(stream, LayoutParams(-1, -2, 1f).apply { topMargin = dp(8) })
                }, LayoutParams(0, -1, 1f).apply { marginEnd = dp(4) })
                addView(remote, LayoutParams(0, -1, 3f).apply { marginStart = dp(4) })
            }, spaced(10))
            export.addView(exportTitle, LayoutParams(-1, -2))
            root.addView(export, spaced(8))
        }

        fun bindStream() {
            showLive()
            if (!streamAction.update(supportsStream, streamStatus)) return
            stream.visibility = if (streamAction.visible) VISIBLE else GONE
            streamState.show(streamAction.status.orEmpty())
            describeStreamState()
            ViewCompat.setStateDescription(stream, streamAction.status)
        }

        /** This app knows its own stream. From another app only the camera's mode is known, and only in a remote session. */
        private fun showLive() {
            val streaming = streamLive(address)
            val shown = streaming || bound?.liveMode == true
            live.visibility = if (shown) VISIBLE else GONE
            if (!shown) return
            live.setColorFilter(if (streaming) palette.shutter else palette.blue)
            live.tooltipText = context.getString(if (streaming) R.string.library_on_air else R.string.library_live)
            live.contentDescription = "${live.tooltipText}: $name"
        }

        private fun describeStreamState() {
            streamState.contentDescription = streamAction.status?.let { "$it: $name" }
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
                launch.contentDescription = "${launch.tooltipText}: $name"
                wake.contentDescription = "${wake.tooltipText}: $name"
                recording.contentDescription = "${recording.tooltipText}: $name"
                retry.tooltipText = "${context.getString(R.string.library_launch_failed)}. ${context.getString(R.string.library_retry_connection)}"
                retry.contentDescription = "${retry.tooltipText}: $name"
                remote.contentDescription = context.getString(R.string.library_open_remote, name)
                files.contentDescription = context.getString(R.string.library_open_files, name)
                stream.contentDescription = context.getString(R.string.rtmp_title, name)
                exportTitle.contentDescription = "${exportTitle.text}: $name"
                describeStreamState()
            }
            if (old?.remembered != row.remembered) {
                menu.visibility = if (row.remembered) VISIBLE else GONE
                root.setOnLongClickListener(if (row.remembered) OnLongClickListener { onMenu(address); true } else null)
                root.isLongClickable = row.remembered
            }
            if (renamed || old.phase != row.phase || old.lastConnection != row.lastConnection || old.freshFields != row.freshFields ||
                !sameReadings(old, row)) {
                showMeasurements(row, old == null || old.phase != row.phase)
            }
            if (old == null || old.clock != row.clock) showClock(row)
            if (old?.connectOnLaunch != row.connectOnLaunch) {
                launch.visibility = if (row.connectOnLaunch) VISIBLE else GONE
            }
            if (old == null || old.recovery != row.recovery) {
                retry.visibility = if (row.recovery == Recovery.RETRY) VISIBLE else GONE
                wake.visibility = if (row.recovery == Recovery.WAKE) VISIBLE else GONE
            }
            if (old?.recording != row.recording) recording.visibility = if (row.recording) VISIBLE else GONE
            statusRow.bind(row.phase, name)
            if (old != null && old.phase == row.phase && old.remembered == row.remembered &&
                old.availability == row.availability && old.compatible == row.compatible) return
            val offline = row.phase == null || row.phase == Phase.STOPPED
            val range = if (offline && row.remembered) row.availability.label()?.let(context::getString) else null
            val hint = when {
                !row.compatible -> context.getString(R.string.dashboard_unsupported)
                offline && !row.remembered -> context.getString(R.string.dashboard_nearby)
                else -> null
            }
            val description = if (range != null && hint != null) "$range · $hint" else range ?: hint
            detail.show(hint.orEmpty())
            ViewCompat.setStateDescription(title, description)
            lastConnection.icon(when (row.availability.takeIf { range != null }) {
                Availability.IN_RANGE -> R.drawable.ic_signal_in_range
                Availability.NOT_FOUND -> R.drawable.ic_signal_out_of_range
                else -> R.drawable.ic_reading_time
            }, 15)
            lastConnection.tooltipText = range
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

        fun refreshDates() {
            bound?.let {
                showMeasurements(it, rebuild = true)
                showClock(it)
            }
        }

        private fun showClock(row: Camera) {
            val state = row.clock
            clock.setTextColor(if (state?.accepted == false) palette.warning else palette.muted)
            clock.icon(R.drawable.ic_reading_time, 15)
            clock.show(if (state == null) "" else context.getString(
                if (state.accepted) R.string.clock_set else R.string.clock_missed, context.readingTime(state.at, renderedDay)))
        }

        private fun showMeasurements(row: Camera, rebuild: Boolean) {
            val groups = libraryMeasurements(row.readings, row.phase, row.freshFields)
            val current = groups[null].orEmpty()
            val charge = row.readings[Field.BATTERY]?.value?.toIntOrNull()?.takeIf { it in 0..100 }
                ?.let { context.getString(R.string.dashboard_percent, it) }
            val free = row.readings[Field.SPACE]?.value?.toLongOrNull()?.takeIf { it >= 0 }?.let(context::freeSpace)
            val connected = row.lastConnection
            val at = connected ?: groups.keys.filterNotNull().maxOrNull()?.times(60_000L)
            val heading = if (connected == null) R.string.camera_history else R.string.library_last_connected
            lastConnection.show(if (at == null || at <= 0) ""
                else "${context.getString(heading)} · ${context.readingTime(at, renderedDay)}")
            fun stamp(field: Field): String? = row.readings[field]?.takeUnless { field in current }
                ?.let { context.readingTime(it.at, renderedDay) }
            battery.bind(name, charge, stamp(Field.BATTERY))
            space.bind(name, free, stamp(Field.SPACE))
            if (!rebuild && groups == layoutGroups) {
                for ((field, view) in fields) {
                    val value = row.readings.getValue(field).value
                    if (view.tag != value) view.bindMeasurement(field, value, stamp(field))
                }
                return
            }
            layoutGroups = groups
            fields.clear()
            readings.removeAllViews()
            if (groups.isEmpty()) {
                readings.addView(label(13f, palette.muted).apply { setText(R.string.camera_no_data) }, spaced(8))
                return
            }
            val ordered = groups.values.flatten().filterNot { it == Field.BATTERY || it == Field.SPACE }.sorted()
            val wide = resources.configuration.fontScale < 1.3f && resources.configuration.screenWidthDp >= 350
            for (pair in ordered.chunked(if (wide) 2 else 1)) {
                val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
                for (field in pair) {
                    val view = label(14f, if (field in current) palette.ink else palette.stale, true)
                    view.gravity = Gravity.CENTER_VERTICAL
                    view.fontFeatureSettings = "tnum"
                    view.bindMeasurement(field, row.readings.getValue(field).value, stamp(field))
                    fields[field] = view
                    line.addView(view, LayoutParams(0, -2, 1f).apply {
                        if (field == pair.first()) marginEnd = dp(4) else marginStart = dp(4)
                    })
                }
                readings.addView(line, spaced(6))
            }
        }
    }

    private fun TextView.icon(resource: Int, size: Int) {
        val drawable = AppCompatResources.getDrawable(context, resource)?.mutate() ?: return
        drawable.setTint(currentTextColor)
        drawable.setBounds(0, 0, dp(size), dp(size))
        compoundDrawablePadding = dp(5)
        setCompoundDrawablesRelative(drawable, null, null, null)
    }

    private fun timeLabel() = label(12f, palette.muted).apply {
        fontFeatureSettings = "tnum"
        gravity = Gravity.CENTER_VERTICAL
        icon(R.drawable.ic_reading_time, 15)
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

        fun bind(name: String, value: String?, timestamp: String?) {
            val fresh = timestamp == null && value != null
            root.tooltipText = timestamp?.let { context.getString(R.string.library_previous, it) }
            val display = value ?: context.getString(R.string.dashboard_unavailable)
            if (number.text != display) number.text = display
            val color = if (fresh) palette.ink else palette.stale
            if (number.currentTextColor != color) number.setTextColor(color)
            val reading = when {
                value == null -> context.getString(R.string.camera_no_data)
                fresh -> value
                else -> context.getString(R.string.library_previous, "$value, $timestamp")
            }
            root.contentDescription = context.getString(description, name, reading)
        }
    }

    private fun TextView.bindMeasurement(field: Field, value: String, observed: String?) {
        var description: String? = null
        when (field) {
            Field.MODE -> text = mode(value)
            Field.FORMAT -> text = value
            Field.PHOTOS, Field.TIME_LEFT -> {
                val photos = field == Field.PHOTOS
                val n = value.toLong()
                text = if (photos) numbers.format(n) else String.format(locale, "%d:%02d:%02d", n / 3600, n / 60 % 60, n % 60)
                if (tag == null) icon(if (photos) R.drawable.ic_media_photo else R.drawable.ic_media_video, 20)
                description = context.getString(if (photos) R.string.dashboard_photos_remaining else R.string.dashboard_time_remaining, text)
            }
            Field.TEMPERATURE -> setText(when (value) {
                "1" -> R.string.dashboard_temp_warning
                "2" -> R.string.dashboard_temp_block
                else -> R.string.dashboard_temp_shutdown
            })
            Field.BATTERY, Field.SPACE -> error("Displayed in history tiles")
        }
        tooltipText = if (observed == null) description else "${description ?: text} · $observed"
        contentDescription = tooltipText
        tag = value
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
        val arrow = AppCompatResources.getDrawable(context, R.drawable.ic_remote_chevron)?.mutate()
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
        if (title == R.string.library_remote) chevron(ink) else {
            setPadding(dp(2), dp(8), dp(2), dp(8))
            // Fit short labels on one line, but let long translations wrap at a readable size.
            val preferred = textSize
            val labelWidth = paint.measureText(text.toString())
            addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
                val width = right - left - paddingLeft - paddingRight
                val fit = preferred * (width - dp(1)) / labelWidth
                val size = fit.coerceAtMost(preferred).coerceAtLeast(dp(12).toFloat())
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size)
                textScaleX = (fit / size).takeIf { it in .85f..1f } ?: 1f
            }
        }
        setOnClickListener { click() }
    }
}
