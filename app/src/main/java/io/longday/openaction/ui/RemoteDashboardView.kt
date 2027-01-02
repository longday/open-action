package io.longday.openaction.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ImageView
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.AppCompatButton
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import android.view.ViewGroup
import io.longday.openaction.core.SavedCameras
import io.longday.openaction.rsdk.CameraReadings
import io.longday.openaction.rsdk.CameraReadings.Field
import io.longday.openaction.rsdk.GpsPosition
import io.longday.openaction.ui.main.LibraryNavigation.Page
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import io.longday.openaction.R
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.longday.openaction.core.Availability
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.core.ScanAction
import io.longday.openaction.core.ScanBlock
import io.longday.openaction.core.ScanStatus
import io.longday.openaction.export.ExportState
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.rsdk.SwitchAvailability
import io.longday.openaction.ui.RemoteDashboardControls.Inputs
import java.text.NumberFormat
import java.util.IdentityHashMap
import java.util.Locale

/** Launch surface for the camera remote. Styling and graphics are independently authored. */
internal class RemoteDashboardView(context: Context) : LinearLayout(context) {
    data class Camera(val id: String, val label: String, val remembered: Boolean, val compatible: Boolean,
        val phase: GpsSyncState.Phase? = null, val availability: Availability = Availability.IN_RANGE,
        val connectOnLaunch: Boolean = false, val freshFields: Set<Field> = emptySet(),
        val readings: Map<Field, CameraReadings.Reading> = emptyMap(),
        val recovery: CameraLibraryView.Recovery? = null, val lastConnection: Long? = null,
        val recording: Boolean = false, val clock: SavedCameras.Clock? = null,
        val exports: Boolean = false, val liveMode: Boolean = false, val opensAtLaunch: Boolean = false)
    private val palette = DashboardPalette.forMode(AppearanceSettings.dark(resources.configuration))
    val surfaceColor get() = palette.background
    private val panel = palette.panel
    private val ink = palette.ink
    private val muted = palette.muted
    private class Binding(val control: RemoteControl, val hasLongAction: Boolean, val stateLabel: CharSequence?) {
        var blocked: UnavailableReason? = null
    }
    private val bindings = IdentityHashMap<View, Binding>()
    private var inputs = Inputs(GpsSyncState.Phase.STOPPED, GpsSyncState.RemoteStatus(), false, false,
        false, SwitchAvailability.NO_LINK, false)
    private var shutterStart = true
    private var explanation: Toast? = null
    val library = CameraLibraryView(context)
    var onExport: () -> Unit = {}
    private val exportDetails = column().apply {
        isVisible = false
        setPadding(dp(12), dp(4), dp(12), dp(12))
        LayoutInflater.from(ContextThemeWrapper(context, R.style.ThemeOverlay_OpenAction_Panel)).inflate(R.layout.view_export_run, this)
    }
    private var exportCamera: String? = null
    /** For a run whose camera is unknown, and for a camera that is not saved. */
    private val exportPanel = column()
    private val exportRun = ExportRun(exportDetails, scrolls = true)
    private val refresh = SwipeRefreshLayout(context)
    private val preferences = column()
    private val settingsGps = navigation(R.string.dashboard_gps_settings)
    private val empty = text(16f, muted, false).apply { setText(R.string.library_empty); gravity = Gravity.CENTER; minimumHeight = dp(96) }
    private val pending = text(15f, ink, true).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val back = ImageButton(context).apply {
        background = actionShape(surfaceColor, 24)
        setImageResource(R.drawable.ic_video_back)
        imageTintList = ColorStateList.valueOf(ink)
        contentDescription = context.getString(R.string.library_back)
        setOnClickListener { onBack() }
    }
    private var page = Page.LIBRARY
    private val scroll = ScrollView(context)
    private val header = strip()
    private var viewportHeight = 0
    private val title = text(20f, ink, true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
    }
    private val unlockHint = text(13f, palette.blue, true).apply {
        setText(R.string.dashboard_hold_unlock)
        visibility = GONE
    }
    private val touchLock = ImageButton(context).apply {
        background = actionShape(panel, 24)
        imageTintList = ColorStateList.valueOf(ink)
        setImageResource(R.drawable.ic_remote_unlocked)
        contentDescription = context.getString(R.string.dashboard_hold_lock)
    }
    private val keepAwakeSwitch = option(R.string.dashboard_keep_awake)
    private val gestureSwitch = option(R.string.dashboard_enable_gestures)
    val searchAfterRestart = option(R.string.search_after_restart)
    val saveLogs = option(R.string.save_logs)
    val errorReports = option(R.string.error_reports)
    private val logFolder = navigation(R.string.log_folder_none).apply { bindControl { onLogFolder() } }
    var onLogFolder: () -> Unit = {}
    fun renderLogFolder(text: String) { logFolder.text = text }
    /** Hidden unless the app updates itself. */
    val updates = column().apply { isVisible = false }
    val updateCheck = option(R.string.update_auto_check)
    val updateDownload = option(R.string.update_auto_download)
    val updateNow = navigation(R.string.update_check)
    val updateStatus = text(13f, muted, false).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val appearance = navigation(R.string.appearance_title)
    private val recordingHaptics = navigation(R.string.recording_vibration)
    private val recordingNotices = navigation(R.string.notices_title)
    val controlsLocked get() = inputs.touchLocked
    val gesturesEnabled get() = page == Page.REMOTE && gestureSwitch.isChecked
    private var eatingTouch = false
    private var anchors = emptyMap<Int, RemoteGestures.Delta>()
    private var gestureAt = 0L
    private var armedGesture: ((RemoteGestures.Action) -> Unit)? = null
    private val sessionLabel = text(19f, ink, true).apply {
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(12, 19, 1, TypedValue.COMPLEX_UNIT_SP)
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val metric = text(36f, ink, true).apply {
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(16, 36, 1, TypedValue.COMPLEX_UNIT_SP)
        fontFeatureSettings = "tnum"
    }
    private val mode = text(16f, muted, true)
    private var lastPosition: Pair<String?, GpsPosition>? = null
    /** The last known recording state. It never says that a camera without a link records. */
    private data class LastRecording(val camera: String?, val recording: Boolean = false, val seconds: Int? = null)
    private var lastRecording = LastRecording(null)
    private val positionLabel = text(14f, palette.stale, true).apply {
        setLines(2)
        gravity = Gravity.CENTER
        fontFeatureSettings = "tnum"
    }
    private val remaining = text(14f, muted, false)
    private val thermal = text(14f, palette.warning, true)
    private val quickSwitch = button(context.getString(R.string.dashboard_quick_switch), panel, ink)
    private val shootingDetails = text(15f, ink, true)
    private val sdRemaining = text(15f, ink, true)
    private val cameraBattery = text(17f, ink, true)
    private val phoneLean = navigation(R.string.phone_lean_title).apply {
        bindControl { onPhoneLean() }
    }
    private val phoneBattery = text(17f, ink, true)
    private var shutterLabel = 0
    private val shutter = object : AppCompatButton(context) {
        private var pressedAction = 0
        private var pressedCamera: String? = null

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                pressedAction = shutterLabel
                pressedCamera = lastSelected
            } else if (event.actionMasked == MotionEvent.ACTION_UP &&
                (pressedAction != shutterLabel || pressedCamera != lastSelected)
            ) {
                // Never turn an in-flight Start tap into Stop, or target a different camera.
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                return true
            }
            return super.dispatchTouchEvent(event)
        }
    }.apply { backgroundTintList = null }
    private val highlight = button(context.getString(R.string.dashboard_highlight), palette.blue, palette.onBlue).apply {
        maxLines = 2
        setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, TypedValue.COMPLEX_UNIT_SP)
    }
    private val stop = button(context.getString(R.string.remote_stop), surfaceColor, ink).apply {
        maxLines = 2
        setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, TypedValue.COMPLEX_UNIT_SP)
    }
    private var stopPending = false
    private val showStop = Runnable { stop.visibility = View.VISIBLE }
    private val sleep = button(context.getString(R.string.dashboard_sleep_title), panel, ink)
    private val disconnect = button(context.getString(R.string.remote_disconnect), panel, ink)
    private val retry = ImageButton(context).apply {
        background = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, null)
        setImageResource(R.drawable.ic_retry_connection)
        setColorFilter(palette.warning)
        contentDescription = context.getString(R.string.library_retry_connection)
        tooltipText = contentDescription
    }
    private val scan = button(context.getString(R.string.library_add), surfaceColor, palette.blue).apply {
        maxWidth = dp(142)
    }
    private val scanProgress = LinearProgressIndicator(context).apply {
        isIndeterminate = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val scanMessage = text(15f, ink, true).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val scanHint = text(13f, muted, false)
    private val scanAction = button("", palette.blue, palette.onBlue)
    private val scanStatusCard = column().apply {
        background = rounded(panel, 14)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        addView(scanProgress, LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        addView(scanMessage)
        addView(scanHint, LayoutParams(-1, -2).apply { topMargin = dp(6) })
        addView(scanAction, LayoutParams(-1, -2).apply { topMargin = dp(8) })
        visibility = View.GONE
    }
    var onScanAction: (ScanAction) -> Unit = {}
    private var recoveryAction = ScanAction.SCAN_AGAIN
    private val modeTile = tile(R.string.dashboard_shooting_details, shootingDetails, R.string.dashboard_mode_title)
    private val cameraTile = tile(R.string.dashboard_camera_battery, cameraBattery, R.string.battery_history_title)
    private val phoneTile = tile(R.string.dashboard_phone_battery, phoneBattery, R.string.battery_history_title)
    private val sdTile = tile(R.string.dashboard_sd_remaining, sdRemaining, R.string.sd_history_title)
    private val capture = column()
    private val connection = ConnectionStrip(context, palette)
    private val discovery = column()
    private val tools = column()
    private val gpsSettings = navigation(R.string.dashboard_gps_settings)
    private val groupStart = button(context.getString(R.string.dashboard_group_start), panel, ink)
    private val groupStop = button(context.getString(R.string.dashboard_group_stop), panel, ink)
    private val group = strip().apply {
        visibility = View.GONE
        addView(groupStart, LayoutParams(0, -2, 1f).apply { marginEnd = dp(5) })
        addView(groupStop, LayoutParams(0, -2, 1f).apply { marginStart = dp(5) })
    }
    private val liveBackground = rounded(panel, 18)
    private val shutterRow = object : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val side = (MeasureSpec.getSize(widthMeasureSpec) - dp(76)) / 2 - dp(12)
            stop.layoutParams.width = side.coerceIn(0, dp(140))
            highlight.layoutParams.width = stop.layoutParams.width
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    private val statusColumn = column()
    private val detailColumn = column()
    private val livePanel = object : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // ScrollView gives its body unbounded height. Anchor to the viewport instead.
            val center = viewportHeight / 2 - this@RemoteDashboardView.paddingTop -
                header.measuredHeight - (header.layoutParams as LayoutParams).bottomMargin -
                (if (unlockHint.isVisible) unlockHint.measuredHeight else 0)
            val sideBySide = center < dp(180) && MeasureSpec.getSize(widthMeasureSpec) >= dp(420)
            val axis = if (sideBySide) HORIZONTAL else VERTICAL
            if (orientation != axis) {
                orientation = axis
                statusColumn.layoutParams = columnParams(sideBySide)
                detailColumn.layoutParams = columnParams(sideBySide)
            }
            shutterRow.layoutParams.width = if (sideBySide) minOf(dp(268), MeasureSpec.getSize(widthMeasureSpec) / 2) else -1
            val space = (center - dp(76) / 2).coerceAtLeast(0)
            val top = if (sideBySide) space else dp(8)
            setPadding(dp(12), top, dp(12), dp(14))
            statusColumn.minimumHeight = if (sideBySide) 0 else (space - top).coerceAtLeast(0)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        private fun columnParams(wide: Boolean) =
            if (wide) LayoutParams(0, -2, 1f) else LayoutParams(-1, -2)
    }.apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = liveBackground
    }
    private val guideCard = column().apply {
        visibility = View.GONE
        background = rounded(panel, 14)
        setPadding(dp(12), dp(12), dp(12), dp(4))
        addView(text(14f, ink, true).apply { setText(R.string.guide_offer) })
        addView(strip().apply {
            addView(button(context.getString(R.string.guide_title), palette.blue, palette.onBlue).apply {
                bindControl { onGuide() }
            }, LayoutParams(0, -2, 1f).apply { marginEnd = dp(5) })
            addView(button(context.getString(R.string.guide_skip), panel, ink).apply {
                bindControl { onGuideSkip() }
            }, LayoutParams(-2, -2).apply { marginStart = dp(5) })
        }, LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }
    private val accessText = text(14f, ink, true)
    private val accessCard = column().apply {
        visibility = View.GONE
        background = rounded(panel, 14)
        setPadding(dp(12), dp(12), dp(12), dp(4))
        addView(accessText)
        addView(strip().apply {
            addView(button(context.getString(R.string.access_check), palette.blue, palette.onBlue).apply {
                bindControl { onAccess() }
            }, LayoutParams(0, -2, 1f).apply { marginEnd = dp(5) })
            addView(button(context.getString(R.string.access_skip), panel, ink).apply {
                bindControl { onAccessLater() }
            }, LayoutParams(-2, -2).apply { marginStart = dp(5) })
        }, LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }
    private var needsAccess = false
    /** Names of the permissions to ask for. */
    var missingAccess: String? = null
        set(value) {
            field = value
            renderAccess(needsAccess)
        }
    var onAccess: () -> Unit = {}
    var onAccessLater: () -> Unit = {}
    private var lastSelected: String? = null

    var onScan: () -> Unit = {}
    var onRefresh: () -> Unit = {}
    var onBack: () -> Unit = {}
    var onSettings: () -> Unit = {}
    var onLocalVideo: () -> Unit = {}
    var onContribute: () -> Unit = {}
    var onCloseApp: () -> Unit = {}
    var onShutter: (Boolean) -> Unit = {}
    var onDisconnect: () -> Unit = {}
    var onRetry: () -> Unit = {}
    var onGpsSettings: () -> Unit = {}
    var onModePress: (openDialog: Boolean) -> Unit = {}
    var onGroup: (Boolean) -> Unit = {}
    var onQuickSwitch: () -> Unit = {}
    var onHighlight: () -> Unit = {}
    var onSleep: () -> Unit = {}
    var onLockChanged: () -> Unit = {}
    var onBatteryHistory: (phone: Boolean) -> Unit = {}
    var onStorageHistory: (String) -> Unit = {}
    var onPhoneLean: () -> Unit = {}
    var onLog: () -> Unit = {}
    var onGuide: () -> Unit = {}
    var onGuideSkip: () -> Unit = {}

    /** The export card opens while a run goes on and then keeps only its result. */
    fun renderExport(state: ExportState) {
        exportDetails.isVisible = exportRun.show(state)
        exportCamera = state.camera
        placeExport()
    }

    private fun placeExport() {
        val placed = library.placeExport(exportDetails, exportCamera)
        if (!placed && exportDetails.parent !== exportPanel) {
            (exportDetails.parent as? ViewGroup)?.removeView(exportDetails)
            exportPanel.addView(exportDetails)
        }
        exportPanel.isVisible = !placed && (exportDetails.isVisible || !library.exports)
    }

    /** [needed] while a camera connects on its own. */
    fun renderAccess(needed: Boolean) {
        needsAccess = needed
        val missing = missingAccess
        accessCard.isVisible = needed && missing != null && !guideCard.isVisible
        if (missing != null) accessText.text = context.getString(R.string.access_offer, missing)
    }

    fun renderGuide(offer: Boolean) { guideCard.visibility = if (offer) View.VISIBLE else View.GONE }
    var onGesture: (RemoteGestures.Action) -> Unit = {}

    init {
        orientation = VERTICAL
        setBackgroundColor(surfaceColor)
        setPadding(dp(16), dp(8), dp(16), dp(12))
        val body = column()
        scroll.addView(body)
        refresh.addView(scroll)
        refresh.setColorSchemeColors(palette.blue)
        refresh.setOnRefreshListener { onRefresh(); refresh.isRefreshing = false }
        addView(refresh, LayoutParams(-1, -1))
        body.addView(header.apply {
            isBaselineAligned = false
            addView(back, LayoutParams(dp(48), dp(48)))
            addView(title, LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            addView(scan, LayoutParams(-2, -2))
            addView(touchLock, LayoutParams(dp(48), dp(48)))
        }, spaced())
        body.addView(unlockHint.apply { gravity = Gravity.CENTER }, LayoutParams(-1, -2))
        touchLock.setOnClickListener {
            Toast.makeText(context, touchLock.contentDescription, Toast.LENGTH_SHORT).show()
        }
        touchLock.setOnLongClickListener { setTouchLocked(!controlsLocked); true }

        body.addView(connection, spaced())
        body.addView(capture)
        connection.addAction(retry, LayoutParams(dp(48), dp(48)))
        retry.bindControl { onRetry() }
        connection.bindControl { lastSelected?.let(library.onConnections) }
        statusColumn.apply {
            gravity = Gravity.CENTER
            setPadding(dp(6), 0, dp(6), dp(8))
            // The state names differ in length: keep one height and shrink the text instead.
            sessionLabel.measure(0, 0)
            addView(sessionLabel, LayoutParams(-1, sessionLabel.measuredHeight))
            addView(metric, LayoutParams(-1, -2))
            addView(mode, LayoutParams(-1, -2).apply { topMargin = dp(4) })
            addView(positionLabel, LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
        detailColumn.apply {
            setPadding(dp(6), 0, dp(6), 0)
            addView(remaining, LayoutParams(-1, -2).apply { topMargin = dp(6) })
            addView(thermal, LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
        for (label in listOf(sessionLabel, metric, mode, remaining, thermal)) {
            label.gravity = Gravity.CENTER
        }
        livePanel.addView(statusColumn, LayoutParams(-1, -2))
        // Highlight and Stop have their own slots beside the shutter, so that their appearance does not move anything.
        shutterRow.addView(highlight, FrameLayout.LayoutParams(0, dp(56), Gravity.START or Gravity.CENTER_VERTICAL))
        shutterRow.addView(shutter, FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER))
        shutterRow.addView(stop, FrameLayout.LayoutParams(0, dp(56), Gravity.END or Gravity.CENTER_VERTICAL))
        livePanel.addView(shutterRow, LayoutParams(-1, dp(76)))
        livePanel.addView(detailColumn, LayoutParams(-1, -2))
        capture.addView(livePanel, spaced())
        capture.addView(modeTile, spaced())
        capture.addView(group, spaced())
        shutter.bindControl(RemoteControl.SHUTTER) { onShutter(shutterStart) }
        stop.bindControl(RemoteControl.STOP) { onShutter(false) }
        highlight.visibility = GONE
        highlight.bindControl { onHighlight() }
        bindings[modeTile] = Binding(RemoteControl.MODE, false, null)
        modeTile.setOnClickListener { onModePress(true) }
        modeTile.setOnLongClickListener { onModePress(false); true }
        modeTile.isLongClickable = false
        groupStart.bindControl(RemoteControl.GROUP_START) { onGroup(true) }
        groupStop.bindControl(RemoteControl.GROUP_STOP) { onGroup(false) }

        body.addView(discovery)
        discovery.addView(guideCard, spaced())
        discovery.addView(accessCard, spaced())
        discovery.addView(pending, spaced())
        discovery.addView(empty, spaced())
        discovery.addView(library)
        // Below the cameras, so that its appearance does not move them.
        discovery.addView(scanStatusCard, spaced())
        discovery.addView(exportPanel.apply {
            background = rounded(panel, 18)
            // The shadow belongs to the whole card. On the title it would fall on the details.
            elevation = dp(2).toFloat()
            addView(navigation(R.string.export_title).apply {
                stateListAnimator = null
                bindControl { onExport() }
            }, LayoutParams(-1, -2))
        }, spaced())
        placeExport()
        discovery.addView(navigation(R.string.video_tools).apply {
            bindControl { onLocalVideo() }
        }, spaced())
        discovery.addView(navigation(R.string.library_settings).apply {
            bindControl { onSettings() }
        }, spaced())
        discovery.addView(navigation(R.string.library_contribute).apply {
            bindControl { onContribute() }
        }, spaced())
        discovery.addView(button(context.getString(R.string.library_close_app), panel, ink).apply {
            bindControl { onCloseApp() }
        }, spaced())
        discovery.addView(text(12f, muted, false).apply {
            setText(R.string.library_refresh)
            gravity = Gravity.CENTER
        }, spaced())
        scan.bindControl(RemoteControl.SCAN) { onScan() }
        scanAction.bindControl(RemoteControl.SCAN) { onScanAction(recoveryAction) }

        body.addView(tools)
        tools.addView(strip().apply {
            addView(cameraTile, LayoutParams(0, -1, 1f).apply { marginEnd = dp(5) })
            addView(phoneTile, LayoutParams(0, -1, 1f).apply { marginStart = dp(5) })
        }, spaced())
        cameraTile.bindControl { onBatteryHistory(false) }
        phoneTile.bindControl { onBatteryHistory(true) }
        tools.addView(sdTile, spaced())
        sdTile.bindControl { lastSelected?.let(onStorageHistory) }
        tools.addView(phoneLean, spaced())
        tools.addView(gpsSettings, spaced())
        gpsSettings.bindControl(RemoteControl.GPS_SETTINGS) { onGpsSettings() }

        body.addView(preferences)
        preferences.addView(keepAwakeSwitch, spaced())
        preferences.addView(gestureSwitch, spaced())
        preferences.addView(recordingHaptics, spaced())
        preferences.addView(recordingNotices, spaced())
        preferences.addView(settingsGps, spaced())
        settingsGps.bindControl(RemoteControl.GPS_SETTINGS) { onGpsSettings() }
        preferences.addView(searchAfterRestart, spaced())
        preferences.addView(navigation(R.string.access_title).apply {
            bindControl { onAccess() }
        }, spaced())
        preferences.addView(saveLogs, spaced())
        preferences.addView(logFolder, spaced())
        preferences.addView(navigation(R.string.log_title).apply {
            bindControl { onLog() }
        }, spaced())
        preferences.addView(errorReports, spaced().apply { bottomMargin = dp(4) })
        preferences.addView(text(13f, muted, false).apply { setText(R.string.error_reports_note) }, spaced())
        preferences.addView(appearance, spaced())
        preferences.addView(navigation(R.string.guide_help).apply {
            bindControl { onGuide() }
        }, spaced())
        preferences.addView(updates)
        updates.addView(text(17f, ink, true).apply { setText(R.string.update_title) }, spaced().apply { topMargin = dp(14) })
        updates.addView(updateCheck, spaced())
        updates.addView(updateDownload, spaced())
        updates.addView(updateNow, spaced())
        updates.addView(updateStatus, spaced())
        body.addView(sleep, spaced().apply { topMargin = dp(24) })
        sleep.bindControl(RemoteControl.SLEEP) { onSleep() }
        body.addView(quickSwitch, spaced())
        quickSwitch.bindControl(RemoteControl.QUICK_SWITCH) { onQuickSwitch() }
        body.addView(disconnect, LayoutParams(-1, -2))
        disconnect.bindControl(RemoteControl.DISCONNECT) { onDisconnect() }
        applyAvailability(inputs)
    }

    internal fun bindRecordingHaptics(show: () -> Unit) = recordingHaptics.bindControl(action = show)
    internal fun bindRecordingNotices(show: () -> Unit) = recordingNotices.bindControl(action = show)

    fun configureOptions(
        keepAwake: Boolean, gestures: Boolean, onKeepAwake: (Boolean) -> Unit,
        onGestures: (Boolean) -> Unit, onAppearance: () -> Unit,
    ) {
        keepScreenOn = keepAwake
        keepAwakeSwitch.isChecked = keepAwake
        gestureSwitch.isChecked = gestures
        keepAwakeSwitch.setOnCheckedChangeListener { _, checked ->
            keepScreenOn = checked
            onKeepAwake(checked)
        }
        gestureSwitch.setOnCheckedChangeListener { _, checked ->
            if (!checked) discardGesture()
            onGestures(checked)
        }
        appearance.bindControl { onAppearance() }
    }

    private fun View.bindControl(
        control: RemoteControl = RemoteControl.TOUCH_GUARDED,
        longAction: (() -> Boolean)? = null,
        action: () -> Unit,
    ) {
        val binding = Binding(control, longAction != null, ViewCompat.getStateDescription(this))
        bindings[this] = binding
        setOnClickListener { if (!explain(binding)) action() }
        setOnLongClickListener { explain(binding) || longAction?.invoke() == true }
        isLongClickable = binding.hasLongAction
    }

    /** Without a current position the last one of this camera stays, muted. */
    fun renderPosition(sent: GpsPosition?) {
        val current = sent?.takeIf { it.current(SystemClock.elapsedRealtime()) }
        if (current != null) lastPosition = lastSelected to current
        val position = current ?: lastPosition?.takeIf { it.first == lastSelected }?.second
        val label = if (position == null) context.getString(R.string.recording_gps_unavailable) else {
            val accuracy = position.accuracyMm?.let { context.getString(R.string.recording_gps_accuracy, it / 1000.0) }
                ?: context.getString(R.string.dashboard_unavailable)
            val coordinates = String.format(Locale.ROOT, "%.7f, %.7f", position.lat1e7 / 1e7, position.lon1e7 / 1e7)
            context.getString(R.string.recording_gps_position, accuracy, coordinates)
        }
        if (positionLabel.text != label) positionLabel.text = label
        positionLabel.setTextColor(if (current == null) palette.stale else ink)
    }

    fun renderModeSetting(availability: SwitchAvailability) {
        if (inputs.modeSwitch != availability) applyAvailability(inputs.copy(modeSwitch = availability))
    }

    fun explainModeIfBlocked(): Boolean = explain(bindings.getValue(modeTile))

    private fun explain(binding: Binding): Boolean {
        val blocked = binding.blocked ?: return false
        val message = context.getString(blocked.message())
        val toast = explanation
        if (toast == null) {
            explanation = Toast.makeText(context, message, Toast.LENGTH_SHORT).also { it.show() }
        } else {
            toast.cancel()
            toast.setText(message)
            toast.show()
        }
        return true
    }

    private fun applyAvailability(next: Inputs) {
        inputs = next
        for ((view, binding) in bindings) {
            val blocked = reason(binding.control, next)
            if (binding.blocked == blocked) continue
            binding.blocked = blocked
            // Even when an action is unavailable its telemetry must stay legible.
            if (view !== modeTile && view !== phoneTile && view !== cameraTile) {
                view.alpha = if (blocked == null) 1f else .45f
            }
            view.isLongClickable = binding.hasLongAction || blocked != null
            ViewCompat.setStateDescription(view, blocked?.let { context.getString(it.message()) } ?: binding.stateLabel)
        }
    }

    private fun UnavailableReason.message(): Int = when (this) {
        UnavailableReason.TOUCH_LOCKED -> R.string.remote_unavailable_touch_locked
        UnavailableReason.LIVESTREAM_HOLDS_LINK -> R.string.remote_unavailable_livestream_holds_link
        UnavailableReason.NO_CAMERA -> R.string.remote_unavailable_no_camera
        UnavailableReason.CONNECTING -> R.string.remote_unavailable_connecting
        UnavailableReason.RECONNECTING -> R.string.remote_unavailable_reconnecting
        UnavailableReason.LINK_NOT_READY -> R.string.remote_unavailable_link_not_ready
        UnavailableReason.SLEEPING -> R.string.remote_unavailable_sleeping
        UnavailableReason.MODEL_LACKS_FEATURE -> R.string.remote_unavailable_model_lacks_feature
        UnavailableReason.NO_FRESH_STATUS -> R.string.remote_unavailable_no_fresh_status
        UnavailableReason.CAMERA_BUSY -> R.string.remote_unavailable_camera_busy
        UnavailableReason.RECORDING -> R.string.remote_unavailable_recording
        UnavailableReason.PRE_RECORDING -> R.string.remote_unavailable_pre_recording
        UnavailableReason.SESSION_ACTIVE -> R.string.remote_unavailable_session_active
        UnavailableReason.SCAN_RUNNING -> R.string.remote_unavailable_scan_running
        UnavailableReason.GPS_LINK_ACTIVE -> R.string.remote_unavailable_gps_link_active
    }

    fun setTouchLocked(value: Boolean) {
        if (controlsLocked == value) return
        applyAvailability(inputs.copy(touchLocked = value))
        discardGesture()
        touchLock.contentDescription = context.getString(if (value) R.string.dashboard_hold_unlock else R.string.dashboard_hold_lock)
        touchLock.setImageResource(if (value) R.drawable.ic_remote_locked else R.drawable.ic_remote_unlocked)
        touchLock.imageTintList = ColorStateList.valueOf(if (value) palette.blue else ink)
        unlockHint.isVisible = value && capture.isVisible
        keepAwakeSwitch.isEnabled = !value
        gestureSwitch.isEnabled = !value
        searchAfterRestart.isEnabled = !value
        saveLogs.isEnabled = !value
        errorReports.isEnabled = !value
        logFolder.isEnabled = !value
        onLockChanged()
    }

    fun renderGroup(visible: Boolean) {
        group.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun discardGesture() {
        anchors = emptyMap()
        armedGesture = null
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                eatingTouch = false
                discardGesture()
                // When gestures are enabled, the parent keeps receiving events even over a blank tile.
                return super.dispatchTouchEvent(event) || (gesturesEnabled && !controlsLocked)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (gesturesEnabled && !controlsLocked) {
                    if (!eatingTouch) {
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        eatingTouch = true
                        armedGesture = onGesture
                    }
                    if (event.pointerCount !in 2..3 || armedGesture == null) discardGesture()
                    else {
                        gestureAt = event.eventTime
                        anchors = (0 until event.pointerCount).associate { i ->
                            event.getPointerId(i) to RemoteGestures.Delta(event.getX(i), event.getY(i))
                        }
                    }
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_UP -> if (eatingTouch) {
                val deltas = if (event.pointerCount == anchors.size) (0 until event.pointerCount).mapNotNull { i ->
                    anchors[event.getPointerId(i)]?.let { RemoteGestures.Delta(event.getX(i) - it.x, event.getY(i) - it.y) }
                } else emptyList()
                val action = if (deltas.size == anchors.size) RemoteGestures.recognize(
                    deltas, dp(76).toFloat(), event.eventTime - gestureAt,
                ) else null
                val callback = armedGesture
                discardGesture()
                if (!controlsLocked && action != null) callback?.invoke(action)
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> if (eatingTouch) {
                eatingTouch = false
                discardGesture()
                return true
            }
        }
        return eatingTouch || super.dispatchTouchEvent(event)
    }

    fun renderScanStatus(status: ScanStatus?, missing: String? = null) {
        if (status == null) {
            scanStatusCard.visibility = View.GONE
            return
        }
        scanStatusCard.visibility = View.VISIBLE
        scanProgress.visibility = if (status is ScanStatus.Scanning) View.VISIBLE else View.GONE
        val message = when (status) {
            is ScanStatus.Scanning -> context.getString(R.string.scan_progress_found, status.found)
            is ScanStatus.Result -> context.getString(R.string.cameras_in_range, status.inRange, status.saved, status.new)
            ScanStatus.Empty -> if (missing == null) context.getString(R.string.scan_empty_title)
                else context.getString(R.string.library_not_found, missing)
            is ScanStatus.Blocked -> when (status.block) {
                ScanBlock.PERMISSION, ScanBlock.PERMISSION_PERMANENT -> context.getString(R.string.scan_permission_needed)
                ScanBlock.BLUETOOTH_OFF -> context.getString(R.string.scan_bluetooth_off)
                ScanBlock.LOCATION_OFF -> context.getString(R.string.scan_location_off)
                ScanBlock.NO_SCANNER -> context.getString(
                    if (status.code == null) R.string.no_bluetooth else R.string.scan_start_unavailable
                )
                ScanBlock.THROTTLED -> context.getString(R.string.scan_failed_throttled)
                ScanBlock.FAILED -> context.getString(R.string.scan_failed_code, status.code)
            }
        }
        if (scanMessage.text != message) scanMessage.text = message
        val hint = when {
            status == ScanStatus.Empty -> R.string.scan_empty_hints
            status is ScanStatus.Blocked && status.block == ScanBlock.PERMISSION_PERMANENT -> R.string.scan_permission_settings_hint
            else -> null
        }
        scanHint.visibility = if (hint == null) View.GONE else View.VISIBLE
        if (hint != null) scanHint.setText(hint)
        scanAction.visibility = if (status is ScanStatus.Scanning) View.GONE else View.VISIBLE
        if (status is ScanStatus.Scanning) return
        val action = (status as? ScanStatus.Blocked)?.block?.action() ?: ScanAction.SCAN_AGAIN
        scanAction.setText(when (action) {
            ScanAction.ALLOW -> R.string.scan_allow
            ScanAction.APP_SETTINGS -> R.string.scan_open_app_settings
            ScanAction.ENABLE_BLUETOOTH -> R.string.turn_on
            ScanAction.LOCATION_SETTINGS -> R.string.scan_open_location_settings
            ScanAction.SCAN_AGAIN -> R.string.scan_again
        })
        recoveryAction = action
    }

    fun renderHighlight(available: Boolean) {
        val connected = inputs.phase == GpsSyncState.Phase.ACTIVE
        highlight.visibility = when {
            controlsLocked || !lastRecording.recording -> GONE
            available -> VISIBLE
            // Without a fresh status it stays in place, blocked.
            connected && inputs.telemetry.recording == true -> GONE
            else -> highlight.visibility
        }
        highlight.isEnabled = available
        highlight.alpha = if (available) 1f else .45f
    }

    fun renderGpsSetting(label: String) {
        gpsSettings.text = context.getString(R.string.dashboard_gps_summary, label)
        settingsGps.text = gpsSettings.text
    }

    fun render(
        rows: List<Camera>, selected: String?, phase: GpsSyncState.Phase, state: GpsSyncState.RemoteStatus,
        phone: Int?, controlReady: Boolean, scanning: Boolean, modeSwitch: SwitchAvailability, livestreamActive: Boolean,
    ) {
        val connected = phase == GpsSyncState.Phase.ACTIVE
        val session = page == Page.REMOTE
        val home = page == Page.LIBRARY
        lastSelected = selected
        val camera = if (session) rows.firstOrNull { it.id.equals(selected, ignoreCase = true) } else null
        val identity = when (page) {
            Page.LIBRARY -> context.getString(R.string.library_title)
            Page.SETTINGS -> context.getString(R.string.library_settings)
            Page.REMOTE -> camera?.label ?: GpsSyncState.cameraName?.takeIf { selected.equals(GpsSyncState.selectedAddress, true) }
                ?: context.getString(R.string.the_camera)
        }
        if (session) {
            connection.bind(phase, selected?.let(library.streamPhase), identity, camera?.connectOnLaunch == true, camera?.opensAtLaunch == true)
        }
        val lines = if (session) 1 else 3
        if (title.maxLines != lines) title.maxLines = lines
        if (title.text != identity) title.text = identity
        back.visibility = if (home) GONE else VISIBLE
        touchLock.visibility = if (session) VISIBLE else GONE
        scan.visibility = if (home) VISIBLE else GONE
        discovery.visibility = scan.visibility
        preferences.visibility = if (page == Page.SETTINGS) VISIBLE else GONE
        empty.visibility = if (rows.isEmpty() && !scanning) VISIBLE else GONE
        refresh.isEnabled = home && !scanning && phase == GpsSyncState.Phase.STOPPED && !livestreamActive
        unlockHint.isVisible = controlsLocked && session
        capture.visibility = touchLock.visibility
        connection.visibility = capture.visibility
        tools.visibility = capture.visibility
        val offline = phase == GpsSyncState.Phase.STOPPED
        // The screen keeps its shape without a connection: actions are blocked, readings are the last ones, muted.
        retry.visibility = if (offline) VISIBLE else INVISIBLE
        disconnect.visibility = if (session) VISIBLE else GONE
        if (home) {
            library.render(rows, selected)
            placeExport()
        }
        val next = Inputs(phase, state, controlReady, scanning, controlsLocked, modeSwitch, livestreamActive)
        val controls = RemoteDashboardControls.from(next)
        scan.setText(if (scanning) R.string.scanning else R.string.library_add)
        val recording = controls.recording
        if (connected && state.recording != null) {
            lastRecording = LastRecording(selected, recording, controls.elapsedSeconds)
        } else if (lastRecording.camera != selected) lastRecording = LastRecording(selected)
        val status = when {
            !session || !connected -> R.string.not_connected
            recording -> R.string.remote_recording
            state.preRecording -> R.string.dashboard_prerecord
            state.recording == false -> R.string.remote_idle
            else -> R.string.remote_record_unknown
        }
        if (sessionLabel.text != context.getText(status)) sessionLabel.setText(status)
        sessionLabel.setTextColor(if (!connected) palette.stale else if (recording) palette.warning else ink)
        liveBackground.setColor(if (recording) palette.recording else panel)
        val seconds = lastRecording.seconds ?: 0.takeIf { !lastRecording.recording && (!connected || state.recording != null) }
        metric.setTextColor(if (recording) ink else palette.stale)
        metric.text = if (seconds == null) "--:--:--" else String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        val unknown = context.getString(R.string.dashboard_unavailable)
        fun last(field: Field) = camera?.readings?.get(field)?.value
        val liveMode = state.mode?.takeIf { connected }
        mode.text = liveMode ?: last(Field.MODE)
        mode.setTextColor(if (liveMode == null) palette.stale else muted)
        val photoMode = if (liveMode == null) last(Field.MODE).equals("photo", ignoreCase = true) else controls.photoMode
        mode.visibility = if (mode.text.isEmpty()) GONE else VISIBLE
        val details = state.shootingDetails?.takeIf { connected }
        // Recording blocks these actions, but does not remove them: pressing the shutter must not move the screen.
        quickSwitch.visibility = if (session) VISIBLE else GONE
        sleep.visibility = quickSwitch.visibility
        shootingDetails.text = details ?: if (photoMode) {
            context.getString(R.string.dashboard_mode_photo)
        } else last(Field.FORMAT)?.takeIf { liveMode == null } ?: unknown
        shootingDetails.setTextColor(if (details == null && !(connected && controls.photoMode)) palette.stale else ink)
        sdRemaining.showReading(camera, Field.SPACE, state.sdRemainingMb?.takeIf { connected && it >= 0 }) {
            context.getString(R.string.dashboard_sd_mb, NumberFormat.getIntegerInstance().format(it))
        }
        val livePhotos = state.remainingPhotos?.takeIf { connected }?.toLong()
        val liveSeconds = state.remainingRecordingSeconds?.takeIf { connected }?.toLong()
        val lastLeft = livePhotos == null && liveSeconds == null
        val photosLeft = livePhotos ?: if (lastLeft && photoMode) last(Field.PHOTOS)?.toLongOrNull() else null
        val secondsLeft = liveSeconds ?: if (lastLeft && !photoMode) last(Field.TIME_LEFT)?.toLongOrNull() else null
        val remainingText = photosLeft?.let {
            context.getString(R.string.dashboard_photos_remaining, NumberFormat.getIntegerInstance().format(it))
        } ?: secondsLeft?.let {
            val time = String.format(Locale.ROOT, "%d:%02d:%02d", it / 3600, it / 60 % 60, it % 60)
            context.getString(R.string.dashboard_time_remaining, time)
        }
        remaining.text = remainingText
        remaining.setTextColor(if (lastLeft) palette.stale else muted)
        remaining.visibility = if (remainingText == null) View.GONE else View.VISIBLE
        val thermalText = if (!connected) null else when (state.cameraTemperature) {
            1 -> R.string.dashboard_temp_warning
            2 -> R.string.dashboard_temp_block
            3 -> R.string.dashboard_temp_shutdown
            else -> null
        }
        thermal.visibility = if (thermalText == null) View.GONE else View.VISIBLE
        thermalText?.let(thermal::setText)
        cameraBattery.showReading(camera, Field.BATTERY, state.cameraBattery?.takeIf { connected && it in 0..100 }?.toLong()) {
            percent(it.toInt())
        }
        phoneBattery.text = percent(phone)
        shutterStart = controls.start
        val action = when {
            !controls.start -> R.string.remote_stop
            photoMode -> R.string.dashboard_photo
            else -> R.string.remote_start
        }
        if (action != shutterLabel) {
            shutter.cancelPendingInputEvents()
            shutterLabel = action
            shutter.contentDescription = context.getString(action)
            shutter.background = shutterShape(stop = !controls.start, photo = photoMode)
        }
        if (!controls.showExplicitStop) {
            removeCallbacks(showStop)
            stopPending = false
            stop.visibility = View.GONE
        } else if (!stopPending) {
            // A new connection reports the recording state a moment later: do not flash the button.
            stopPending = true
            postDelayed(showStop, 2_000L)
        }
        applyAvailability(next)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = MeasureSpec.getSize(heightMeasureSpec)
        if (height != viewportHeight) {
            viewportHeight = height
            livePanel.requestLayout()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
    /** Without a live value the last known one stays, muted. */
    private fun TextView.showReading(camera: Camera?, field: Field, live: Long?, format: (Long) -> String) {
        val last = if (live == null) camera?.readings?.get(field) else null
        val value = live ?: last?.value?.toLongOrNull()?.takeIf { it >= 0 }
        text = value?.let(format) ?: context.getString(R.string.dashboard_unavailable)
        setTextColor(if (live == null) palette.stale else ink)
        contentDescription = if (last == null || value == null) null
            else context.getString(R.string.library_previous, "$text, ${context.readingTime(last.at)}")
    }

    private fun percent(value: Int?): String =
        value?.takeIf { it in 0..100 }?.let { context.getString(R.string.dashboard_percent,it) }
            ?: context.getString(R.string.dashboard_unavailable)
    private fun strip() = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }
    private fun actionShape(color: Int, radius: Int) = pressable(palette.ripple, color, radius)
    private fun spaced() = LayoutParams(-1, -2).apply { bottomMargin = dp(10) }

    private fun option(label: Int) = SwitchCompat(context).apply {
        setText(label)
        textSize = 15f
        setTextColor(ink)
        background = actionShape(panel, 14)
        minimumHeight = dp(52)
        switchPadding = dp(12)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun tile(title: Int, value: TextView, action: Int? = null) = strip().apply {
        background = if (action == null) rounded(panel, 14) else actionShape(panel, 14)
        setPadding(dp(12), dp(10), dp(12), dp(11))
        minimumHeight = dp(56)
        addView(column().apply {
            addView(text(13f, muted, true).apply { setText(title) })
            addView(value)
        }, LayoutParams(0, -2, 1f))
        if (action != null) {
            isFocusable = true
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_remote_chevron)
                imageTintList = ColorStateList.valueOf(palette.blue)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            ViewCompat.replaceAccessibilityAction(this,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                context.getString(action)) { view, _ -> view.performClick() }
        }
    }

    private fun text(size: Float, color: Int, bold: Boolean) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface,Typeface.BOLD)
    }
    private fun shutterShape(stop: Boolean, photo: Boolean): RippleDrawable {
        val ring = rounded(palette.shutterGap, 38).apply { setStroke(dp(3), palette.shutterRing) }
        val center = rounded(if (photo) Color.WHITE else palette.shutter, if (stop) 6 else 30)
        val inset = dp(if (stop) 22 else 8)
        val face = LayerDrawable(arrayOf(ring, center)).apply {
            paddingMode = LayerDrawable.PADDING_MODE_STACK
            setLayerInset(1, inset, inset, inset, inset)
        }
        return RippleDrawable(ColorStateList.valueOf(palette.ripple), face, null)
    }

    fun showPage(next: Page, waitingFor: String?) {
        if (page != next) {
            page = next
            discardGesture()
            scroll.scrollTo(0, 0)
        }
        pending.visibility = if (waitingFor == null) GONE else VISIBLE
        if (waitingFor != null) pending.text = context.getString(R.string.library_connecting, waitingFor)
    }

    private fun navigation(label: Int) = button(context.getString(label), panel, ink).apply {
        val icon = AppCompatResources.getDrawable(context, R.drawable.ic_remote_chevron)?.mutate()
        icon?.setTint(palette.blue)
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, icon, null)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(8))
    }
    private fun button(label: String, color: Int, content: Int) = Button(context).apply {
        text = label
        isAllCaps = false
        isSingleLine = false
        minimumHeight = dp(48)
        setPadding(dp(6), dp(8), dp(6), dp(8))
        setTextColor(content)
        backgroundTintList = null
        background = actionShape(color, 18)
        gravity = Gravity.CENTER
    }
}
