package io.longday.openaction.ui.main

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import io.longday.openaction.R
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.cameraPrefs
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.duml.OsmoCommands
import io.longday.openaction.ui.AppearanceSettings
import io.longday.openaction.ui.CamRow
import java.text.NumberFormat

internal class RtmpForm(
    private val host: MainHost,
    private val camera: CamRow,
    private val stream: RtmpCoordinator,
    private val lookup: (String) -> CamRow?,
    private val gpsBusy: () -> Boolean,
    private val offerRelease: (() -> Unit) -> Unit,
    private val scanning: () -> Boolean,
    private val scan: () -> Unit,
    private val rediscover: () -> Unit,
    back: () -> Unit,
) : LinearLayout(host.activity) {
    private val colors = DashboardPalette.forMode(AppearanceSettings.dark(resources.configuration))
    private val prefs = context.cameraPrefs
    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val settings = host.activity.layoutInflater.inflate(R.layout.stream_settings, body, false)
    private val profiles = StreamProfiles(prefs, context.getString(R.string.stream_profile_default))
    private val startup = StreamStartupPanel(context)
    private val resolution = settings.requireViewById<Spinner>(R.id.rtmpResolution)
    private val quality = settings.requireViewById<Spinner>(R.id.rtmpQuality)
    private val eis = settings.requireViewById<Spinner>(R.id.rtmpEis)
    private val status = TextView(context).apply {
        textSize = 16f
        setTypeface(null, Typeface.BOLD)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val readings = TextView(context).apply {
        textSize = 15f
        setTextColor(colors.ink)
        fontFeatureSettings = "tnum"
        setLineSpacing(dp(4).toFloat(), 1f)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = panel(colors.panel)
    }
    /** Starts by itself once the camera advertises again after Remote, but only to the destination that was confirmed. */
    private var startWhenFound: StreamProfile? = null
    private val stopExisting = MaterialButton(context).apply {
        setText(R.string.stream_send_stop)
        isAllCaps = false
        cornerRadius = dp(14)
        minHeight = dp(48)
        backgroundTintList = ColorStateList.valueOf(colors.panel)
        setTextColor(colors.ink)
        setOnClickListener {
            val row = lookup(camera.mac)
            if (state(row) == StreamAction.START) {
                hideKeyboard()
                stream.stopExisting(checkNotNull(row))
            } else render()
        }
    }
    private val action = MaterialButton(context).apply {
        isAllCaps = false
        cornerRadius = dp(14)
        minHeight = dp(56)
        setOnClickListener { performAction() }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(colors.background)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            view.setPadding(dp(16), dp(8), dp(16), dp(8) + (keyboard - bars).coerceAtLeast(0))
            insets
        }
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_video_back)
                imageTintList = ColorStateList.valueOf(colors.ink)
                setBackgroundColor(colors.background)
                contentDescription = context.getString(R.string.library_back)
                setOnClickListener { back() }
            }, dp(48), dp(48))
            addView(TextView(context).apply {
                text = context.getString(R.string.rtmp_title, camera.name ?: camera.model.name)
                textSize = 19f
                setTypeface(null, Typeface.BOLD)
                setTextColor(colors.ink)
            }, LayoutParams(0, -2, 1f))
        }, -1, -2)
        body.addView(status, LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        body.addView(readings, LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        body.addView(startup, LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        body.addView(settings)
        body.addView(stopExisting, LayoutParams(-1, -2).apply { topMargin = dp(12) })
        addView(ScrollView(context).apply {
            addView(body)
            isVerticalScrollBarEnabled = false
        }, LayoutParams(-1, 0, 1f))
        addView(action, -1, -2)
        for (id in listOf(R.id.rtmpDestination, R.id.rtmpVideo)) {
            val group = settings.requireViewById<LinearLayout>(id)
            group.background = panel(colors.panel)
            for (child in group.children) if (child is TextView && child !is MaterialButton) {
                child.setTextColor(if (child.typeface?.isBold == true) colors.ink else colors.muted)
            }
        }
        StreamProfileControls(settings, profiles, colors, ::render)
        resolution.options(OsmoCommands.STREAM_RESOLUTIONS.keys, "rtmp_res", DEFAULT_STREAM_RESOLUTION)
        quality.options(qualities.keys, "rtmp_quality", DEFAULT_STREAM_QUALITY)
        eis.options(OsmoCommands.STREAM_EIS.keys, "rtmp_eis", "Off")
        if (camera.model.djiStreamType == CameraModel.DJI_TYPE_NONE) {
            eis.isVisible = false
            settings.requireViewById<TextView>(R.id.rtmpEisLabel).setText(R.string.rtmp_eis_unsupported)
        }
        render()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun panel(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(16).toFloat() }

    private fun Spinner.options(keys: Set<String>, key: String, fallback: String) {
        val choices = keys.toList()
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, choices)
        setSelection(choices.indexOf(prefs.getString(key, fallback)).coerceAtLeast(0))
    }

    private fun state(row: CamRow?) = streamAction(camera.mac, stream.rtmpRow?.mac?.takeIf { stream.holdsLink },
        stream.rtmpStreaming, gpsBusy(), row?.inRange == true && row.device != null && row.model.livestream, scanning())

    fun render() {
        val mode = state(lookup(camera.mac))
        val active = mode == StreamAction.CANCEL || mode == StreamAction.STOP
        settings.isVisible = !active
        startup.render(stream, camera.mac)
        stopExisting.isVisible = mode == StreamAction.START
        val message = when (mode) {
            StreamAction.STOP, StreamAction.CANCEL -> stream.statusFor(camera.mac, battery = false)
            StreamAction.BUSY -> context.getString(R.string.rtmp_stop_first)
            StreamAction.SCANNING -> context.getString(R.string.scanning)
            StreamAction.SEARCH -> context.getString(R.string.stream_offline)
            StreamAction.START, StreamAction.DISCONNECT_GPS -> null
        }
        val reason = stream.lastResult(camera.mac)
        val profile = profiles.selected
        val profileHint = when {
            active || profile?.ready == true -> null
            profiles.items.isEmpty() -> context.getString(R.string.stream_profile_new)
            profile == null -> context.getString(R.string.stream_profile_choose)
            profile.url.isBlank() -> context.getString(R.string.rtmp_need_url)
            profile.ssid.isBlank() -> context.getString(R.string.rtmp_need_ssid)
            else -> context.getString(R.string.stream_profile_limit, OsmoCommands.MAX_STREAM_URL_BYTES)
        }
        status.text = listOfNotNull(reason, message, profileHint).joinToString("\n")
        status.isVisible = status.text.isNotEmpty()
        status.background = panel(if (active) colors.selected else colors.panel)
        status.setTextColor(if (active) colors.blue else colors.ink)
        action.setText(when (mode) {
            StreamAction.STOP -> R.string.rtmp_stop_button
            StreamAction.CANCEL -> if (stream.stopping) R.string.rtmp_stop_button else R.string.cancel
            StreamAction.SEARCH -> R.string.rescan
            StreamAction.SCANNING -> R.string.scanning
            else -> R.string.rtmp_start_button
        })
        action.isEnabled = !stream.stopping && mode != StreamAction.BUSY &&
            mode != StreamAction.SCANNING &&
            (mode != StreamAction.START && mode != StreamAction.DISCONNECT_GPS || profile?.ready == true)
        action.backgroundTintList = ColorStateList.valueOf(when {
            !action.isEnabled -> colors.panel
            active -> colors.recording
            else -> colors.blue
        })
        action.setTextColor(when {
            !action.isEnabled -> colors.muted
            active -> colors.warning
            else -> colors.onBlue
        })
        renderReadings()
        val confirmed = startWhenFound ?: return
        if (profile != confirmed) startWhenFound = null
        else if (!scanning()) {
            startWhenFound = null
            // The search is still publishing its result.
            if (mode == StreamAction.START) host.main.post {
                if (isAttachedToWindow && profiles.selected == confirmed) start()
            }
        }
    }

    fun renderReadings() {
        val current = stream.readingsFor(camera.mac)
        val lines = listOfNotNull(
            current?.battery?.let { context.getString(R.string.rtmp_battery, it) },
            current?.freeMb?.let { context.getString(R.string.stream_space, space(it)) },
            current?.recordedS?.let { context.getString(R.string.stream_recorded, DateUtils.formatElapsedTime(it.toLong())) },
        ).joinToString("\n")
        if (readings.text.toString() != lines) readings.text = lines
        readings.isVisible = lines.isNotEmpty()
    }

    /** The same units as on the camera's own screen and card. */
    private fun space(mb: Long): String {
        val format = NumberFormat.getNumberInstance(resources.configuration.locales[0]).apply { maximumFractionDigits = 1 }
        return if (mb < 1024) context.getString(R.string.dashboard_sd_mb, format.format(mb))
            else context.getString(R.string.library_sd_gb, format.format(mb / 1024.0))
    }

    fun hideKeyboard() = WindowInsetsControllerCompat(host.activity.window, this).hide(WindowInsetsCompat.Type.ime())

    private fun performAction() {
        when (state(lookup(camera.mac))) {
            StreamAction.CANCEL, StreamAction.STOP -> stream.stop()
            StreamAction.SEARCH -> scan()
            StreamAction.START -> start()
            StreamAction.DISCONNECT_GPS -> {
                val confirmed = profiles.selected
                offerRelease {
                    if (!isAttachedToWindow) return@offerRelease
                    rediscover()
                    if (scanning() && profiles.selected == confirmed) startWhenFound = confirmed
                }
            }
            else -> render()
        }
    }

    private fun start() {
        val row = lookup(camera.mac)
        if (state(row) != StreamAction.START) return
        val profile = profiles.selected?.takeIf { it.ready } ?: return
        prefs.edit {
            putString("rtmp_res", resolution.selectedItem.toString())
            putString("rtmp_quality", quality.selectedItem.toString())
            putString("rtmp_eis", eis.selectedItem.toString())
        }
        stream.start(checkNotNull(row), profile)
    }

    companion object {
        const val DEFAULT_STREAM_RESOLUTION = "1080p"
        const val DEFAULT_STREAM_QUALITY = "High — 6000 kbps"
        val qualities = linkedMapOf(
            "Smooth — 2500 kbps" to 2500,
            "HD — 4000 kbps" to 4000,
            "High — 6000 kbps" to 6000,
            "Max — 10000 kbps" to 10000,
        )
    }
}
