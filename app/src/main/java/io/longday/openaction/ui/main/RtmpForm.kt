package io.longday.openaction.ui.main

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.wifi.WifiManager
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputLayout
import io.longday.openaction.R
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.cameraPrefs
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.duml.OsmoCommands
import io.longday.openaction.ui.AppearanceSettings
import io.longday.openaction.ui.CamRow

internal class RtmpForm(
    private val host: MainHost,
    private val camera: CamRow,
    private val stream: RtmpCoordinator,
    private val lookup: (String) -> CamRow?,
    private val gpsBusy: () -> Boolean,
    private val scanning: () -> Boolean,
    private val scan: () -> Unit,
    back: () -> Unit,
) : LinearLayout(host.activity) {
    private val colors = DashboardPalette.forMode(AppearanceSettings.dark(resources.configuration))
    private val prefs = context.cameraPrefs
    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val settings = host.activity.layoutInflater.inflate(R.layout.stream_settings, body, false)
    private val urlInput = settings.requireViewById<TextInputLayout>(R.id.rtmpUrlInput)
    private val ssidInput = settings.requireViewById<TextInputLayout>(R.id.rtmpSsidInput)
    private val url = settings.requireViewById<EditText>(R.id.rtmpEndpoint)
    private val ssid = settings.requireViewById<EditText>(R.id.rtmpSsid)
    private val psk = settings.requireViewById<EditText>(R.id.rtmpPsk)
    private val resolution = settings.requireViewById<Spinner>(R.id.rtmpResolution)
    private val quality = settings.requireViewById<Spinner>(R.id.rtmpQuality)
    private val eis = settings.requireViewById<Spinner>(R.id.rtmpEis)
    private val status = TextView(context).apply {
        textSize = 16f
        setTypeface(null, Typeface.BOLD)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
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
        body.addView(stopExisting, LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        body.addView(settings)
        addView(ScrollView(context).apply {
            addView(body)
            isVerticalScrollBarEnabled = false
        }, LayoutParams(-1, 0, 1f))
        addView(action, -1, -2)
        val muted = ColorStateList.valueOf(colors.muted)
        for (id in listOf(R.id.rtmpDestination, R.id.rtmpVideo)) {
            val group = settings.requireViewById<LinearLayout>(id)
            group.background = panel(colors.panel)
            for (child in group.children) when (child) {
                is TextInputLayout -> {
                    child.editText?.setTextColor(colors.ink)
                    child.defaultHintTextColor = muted
                    child.placeholderTextColor = muted
                    child.setEndIconTintList(muted)
                }
                is TextView -> child.setTextColor(if (child.typeface?.isBold == true) colors.ink else colors.muted)
            }
        }
        url.setText(prefs.getString("rtmp_url", ""))
        ssid.setText(prefs.getString("rtmp_ssid", currentSsid()))
        psk.setText(prefs.getString("rtmp_psk", ""))
        url.doAfterTextChanged { if (!it.isNullOrBlank()) urlInput.error = null }
        ssid.doAfterTextChanged { if (!it.isNullOrBlank()) ssidInput.error = null }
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

    @Suppress("DEPRECATION")
    private fun currentSsid(): String = try {
        context.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid
            ?.removeSurrounding("\"")?.takeIf { it != "<unknown ssid>" }.orEmpty()
    } catch (_: SecurityException) { "" }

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
        stopExisting.isVisible = mode == StreamAction.START
        val message = when (mode) {
            StreamAction.STOP, StreamAction.CANCEL -> stream.statusFor(camera.mac)
            StreamAction.DISCONNECT_GPS -> context.getString(R.string.stream_gps_busy)
            StreamAction.BUSY -> context.getString(R.string.rtmp_stop_first)
            StreamAction.SCANNING -> context.getString(R.string.scanning)
            StreamAction.SEARCH -> context.getString(R.string.stream_offline)
            StreamAction.START -> null
        }
        val reason = stream.lastResult(camera.mac)
        status.text = listOfNotNull(reason, message).joinToString("\n")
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
            mode != StreamAction.DISCONNECT_GPS && mode != StreamAction.SCANNING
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
    }

    fun hideKeyboard() = WindowInsetsControllerCompat(host.activity.window, this).hide(WindowInsetsCompat.Type.ime())

    private fun performAction() {
        val row = lookup(camera.mac)
        when (state(row)) {
            StreamAction.CANCEL, StreamAction.STOP -> stream.stop()
            StreamAction.SEARCH -> scan()
            StreamAction.START -> {
                val destination = url.text.toString().trim()
                val network = ssid.text.toString().trim()
                when {
                    destination.isEmpty() -> urlInput.error = context.getString(R.string.rtmp_need_url)
                    network.isEmpty() -> ssidInput.error = context.getString(R.string.rtmp_need_ssid)
                    else -> {
                        prefs.edit {
                            putString("rtmp_url", destination)
                            putString("rtmp_ssid", network)
                            putString("rtmp_psk", psk.text.toString())
                            putString("rtmp_res", resolution.selectedItem.toString())
                            putString("rtmp_quality", quality.selectedItem.toString())
                            putString("rtmp_eis", eis.selectedItem.toString())
                        }
                        hideKeyboard()
                        stream.start(checkNotNull(row))
                    }
                }
            }
            else -> render()
        }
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
