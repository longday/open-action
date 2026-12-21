package dev.konraditurbe.osmosis.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import dev.konraditurbe.osmosis.rsdk.CameraReadings
import dev.konraditurbe.osmosis.rsdk.CameraReadings.Field
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import dev.konraditurbe.osmosis.R
import com.google.android.material.progressindicator.LinearProgressIndicator
import dev.konraditurbe.osmosis.core.Availability
import dev.konraditurbe.osmosis.core.DashboardPalette
import dev.konraditurbe.osmosis.core.ScanAction
import dev.konraditurbe.osmosis.core.ScanBlock
import dev.konraditurbe.osmosis.core.ScanStatus
import dev.konraditurbe.osmosis.rsdk.GpsSyncState
import dev.konraditurbe.osmosis.rsdk.SwitchAvailability
import dev.konraditurbe.osmosis.ui.RemoteDashboardControls.Inputs
import java.util.IdentityHashMap
import java.util.Locale

/** Launch surface for the camera remote. Styling and graphics are independently authored. */
internal class RemoteDashboardView(context: Context) : LinearLayout(context) {
    data class Camera(val id: String, val label: String, val remembered: Boolean, val compatible: Boolean,
        val phase: GpsSyncState.Phase? = null, val availability: Availability = Availability.IN_RANGE,
        val connectOnLaunch: Boolean = false, val freshFields: Set<Field> = emptySet())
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
    private val tray = column()
    private val scroll = ScrollView(context)
    private val header = strip()
    private var viewportHeight = 0
    private val title = text(20f, ink, true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
    }
    private val disconnected = text(13f, muted, false).apply { setText(R.string.dashboard_no_camera) }
    private val unlockHint = text(13f, palette.blue, true).apply {
        setText(R.string.dashboard_hold_unlock)
        visibility = GONE
    }
    // Reserve the hint's measured height during a session, even at large font scales.
    private fun updateUnlockHint(locked: Boolean, session: Boolean) {
        unlockHint.visibility = when {
            locked -> VISIBLE
            session -> INVISIBLE
            else -> GONE
        }
    }
    private val touchLock = ImageButton(context).apply {
        background = actionShape(panel, 24)
        imageTintList = ColorStateList.valueOf(ink)
        setImageResource(R.drawable.ic_remote_unlocked)
        contentDescription = context.getString(R.string.dashboard_hold_lock)
    }
    private val keepAwakeSwitch = option(R.string.dashboard_keep_awake)
    private val gestureSwitch = option(R.string.dashboard_enable_gestures)
    val saveLogs = option(R.string.save_logs)
    private val cameraFiles = navigation(R.string.camera_files)
    private val appearance = navigation(R.string.appearance_title)
    val controlsLocked get() = inputs.touchLocked
    val gesturesEnabled get() = gestureSwitch.isChecked
    private var eatingTouch = false
    private var anchors = emptyMap<Int, RemoteGestures.Delta>()
    private var gestureAt = 0L
    private var armedGesture: ((RemoteGestures.Action) -> Unit)? = null
    private val sessionLabel = text(19f, ink, true).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val metric = text(36f, ink, true).apply {
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(16, 36, 1, TypedValue.COMPLEX_UNIT_SP)
        fontFeatureSettings = "tnum"
    }
    private val mode = text(16f, muted, true)
    private val recordingFormat = text(16f, ink, true)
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
    private val shutter = object : androidx.appcompat.widget.AppCompatButton(context) {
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
    private val highlight = button(context.getString(R.string.dashboard_highlight), palette.blue, palette.onBlue)
    private val stop = button(context.getString(R.string.remote_stop), panel, ink)
    private val sleep = button(context.getString(R.string.dashboard_sleep_title), panel, ink)
    private val disconnect = button(context.getString(R.string.remote_disconnect), panel, ink)
    private val scan = button(context.getString(R.string.dashboard_scan), palette.blue, palette.onBlue)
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
        background = shape(panel, 14)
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
    private val secondary = column()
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
    private val liveBackground = shape(panel, 18)
    private val statusColumn = column()
    private val detailColumn = column()
    private val livePanel = object : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // ScrollView gives its body unbounded height. Anchor to the viewport instead.
            val center = viewportHeight / 2 - this@RemoteDashboardView.paddingTop -
                header.measuredHeight - (header.layoutParams as LayoutParams).bottomMargin
            val sideBySide = center < dp(180) && MeasureSpec.getSize(widthMeasureSpec) >= dp(420)
            val axis = if (sideBySide) HORIZONTAL else VERTICAL
            if (orientation != axis) {
                orientation = axis
                statusColumn.layoutParams = columnParams(sideBySide)
                detailColumn.layoutParams = columnParams(sideBySide)
            }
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
        background = shape(panel, 14)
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
    private var lastRows: List<Camera>? = null
    private var lastSelected: String? = null

    var onScan: () -> Unit = {}
    var onCameraFiles: () -> Unit = {}
    var onCamera: (String) -> Unit = {}
    var onManageCamera: (String) -> Boolean = { false }
    var onShutter: (Boolean) -> Unit = {}
    var onDisconnect: () -> Unit = {}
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
    var onGuide: () -> Unit = {}
    var onGuideSkip: () -> Unit = {}

    fun renderGuide(offer: Boolean) { guideCard.visibility = if (offer) View.VISIBLE else View.GONE }
    var onGesture: (RemoteGestures.Action) -> Unit = {}

    init {
        orientation = VERTICAL
        setBackgroundColor(surfaceColor)
        setPadding(dp(16), dp(8), dp(16), dp(12))
        val body = column()
        scroll.addView(body)
        addView(scroll, LayoutParams(-1, -1))
        body.addView(header.apply {
            addView(column().apply {
                addView(title)
                addView(disconnected)
                addView(unlockHint)
            }, LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            addView(touchLock, LayoutParams(dp(48), dp(48)))
        }, spaced())
        touchLock.setOnClickListener {
            Toast.makeText(context, touchLock.contentDescription, Toast.LENGTH_SHORT).show()
        }
        touchLock.setOnLongClickListener { setTouchLocked(!controlsLocked); true }

        body.addView(capture)
        statusColumn.apply {
            gravity = Gravity.CENTER
            setPadding(dp(6), 0, dp(6), dp(8))
            addView(sessionLabel)
            addView(metric, LayoutParams(-1, -2))
            addView(mode, LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        detailColumn.apply {
            setPadding(dp(6), 0, dp(6), 0)
            addView(recordingFormat, LayoutParams(-1, -2).apply { topMargin = dp(6) })
            addView(remaining, LayoutParams(-1, -2).apply { topMargin = dp(6) })
            addView(thermal, LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
        for (label in listOf(sessionLabel, metric, mode, recordingFormat, remaining, thermal)) {
            label.gravity = Gravity.CENTER
        }
        livePanel.addView(statusColumn, LayoutParams(-1, -2))
        livePanel.addView(shutter, LayoutParams(dp(76), dp(76)))
        livePanel.addView(detailColumn, LayoutParams(-1, -2))
        capture.addView(livePanel, spaced())
        capture.addView(stop, spaced())
        capture.addView(highlight, spaced())
        capture.addView(modeTile, spaced())
        capture.addView(quickSwitch, spaced())
        capture.addView(group, spaced())
        shutter.bindControl(RemoteControl.SHUTTER) { onShutter(shutterStart) }
        stop.bindControl(RemoteControl.STOP) { onShutter(false) }
        highlight.visibility = GONE
        highlight.bindControl { onHighlight() }
        bindings[modeTile] = Binding(RemoteControl.MODE, false, null)
        modeTile.setOnClickListener { onModePress(true) }
        modeTile.setOnLongClickListener { onModePress(false); true }
        modeTile.isLongClickable = false
        quickSwitch.bindControl(RemoteControl.QUICK_SWITCH) { onQuickSwitch() }
        groupStart.bindControl(RemoteControl.GROUP_START) { onGroup(true) }
        groupStop.bindControl(RemoteControl.GROUP_STOP) { onGroup(false) }

        body.addView(guideCard, spaced())
        body.addView(secondary)
        secondary.addView(discovery)
        discovery.addView(tray)
        discovery.addView(scan, spaced())
        discovery.addView(scanStatusCard, spaced())
        discovery.addView(cameraFiles, spaced())
        cameraFiles.bindControl { onCameraFiles() }
        scan.bindControl(RemoteControl.SCAN) { onScan() }
        scanAction.bindControl(RemoteControl.SCAN) { onScanAction(recoveryAction) }

        secondary.addView(tools)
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

        body.addView(text(16f, muted, true).apply { setText(R.string.dashboard_remote_settings) },
            spaced().apply { topMargin = dp(12) })
        body.addView(keepAwakeSwitch, spaced())
        body.addView(gestureSwitch, spaced())
        body.addView(saveLogs, spaced())
        body.addView(appearance, spaced())
        body.addView(navigation(R.string.guide_help).apply {
            bindControl { onGuide() }
        }, spaced())
        body.addView(sleep, spaced().apply { topMargin = dp(24) })
        sleep.bindControl(RemoteControl.SLEEP) { onSleep() }
        body.addView(disconnect, LayoutParams(-1, -2))
        disconnect.bindControl(RemoteControl.DISCONNECT) { onDisconnect() }
        applyAvailability(inputs)
    }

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
        updateUnlockHint(value, capture.visibility == VISIBLE)
        keepAwakeSwitch.isEnabled = !value
        gestureSwitch.isEnabled = !value
        saveLogs.isEnabled = !value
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

    fun renderScanStatus(status: ScanStatus?) {
        if (status == null) {
            scanStatusCard.visibility = View.GONE
            return
        }
        scanStatusCard.visibility = View.VISIBLE
        scanProgress.visibility = if (status is ScanStatus.Scanning) View.VISIBLE else View.GONE
        val message = when (status) {
            is ScanStatus.Scanning -> context.getString(R.string.scan_progress_found, status.found)
            is ScanStatus.Result -> context.getString(R.string.cameras_in_range, status.inRange, status.saved, status.new)
            ScanStatus.Empty -> context.getString(R.string.scan_empty_title)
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
        highlight.visibility = if (available && inputs.telemetry.recording == true && !controlsLocked) VISIBLE else GONE
    }

    fun renderGpsSetting(label: String) {
        gpsSettings.text = context.getString(R.string.dashboard_gps_summary, label)
    }

    fun render(
        rows: List<Camera>, selected: String?, phase: GpsSyncState.Phase, state: GpsSyncState.RemoteStatus,
        phone: Int?, controlReady: Boolean, scanning: Boolean, modeSwitch: SwitchAvailability, livestreamActive: Boolean,
    ) {
        val connected = phase == GpsSyncState.Phase.ACTIVE
        val session = phase != GpsSyncState.Phase.STOPPED
        val sessionChanged = session != (inputs.phase != GpsSyncState.Phase.STOPPED)
        if (sessionChanged) secondary.bringChildToFront(if (session) discovery else tools)
        if (sessionChanged || selected != lastSelected) scroll.scrollTo(0, 0)
        val identity = if (session) {
            rows.firstOrNull { it.id.equals(selected, ignoreCase = true) }?.label
                ?: GpsSyncState.cameraName ?: selected ?: context.getString(R.string.the_camera)
        } else context.getString(R.string.app_name)
        if (title.text != identity) title.text = identity
        disconnected.visibility = if (session) GONE else VISIBLE
        updateUnlockHint(controlsLocked, session)
        capture.visibility = if (session) VISIBLE else GONE
        disconnect.visibility = capture.visibility
        sdTile.visibility = capture.visibility
        if (rows != lastRows || selected != lastSelected) {
            lastRows = rows
            lastSelected = selected
            for (i in 0 until tray.childCount) {
                val card = tray.getChildAt(i) as LinearLayout
                bindings.remove(card)
                if (card.childCount > 1) bindings.remove(card.getChildAt(1))
            }
            tray.removeAllViews()
            for (camera in rows) {
                val card = strip().apply {
                    background = actionShape(if (camera.id.equals(selected, ignoreCase = true)) palette.selected else panel, 14)
                    setPadding(dp(14), dp(10), dp(4), dp(10))
                    minimumHeight = dp(72)
                }
                card.addView(column().apply {
                    addView(text(16f,ink,true).apply { text = camera.label })
                    val subtitle = when {
                        !camera.compatible -> R.string.dashboard_unsupported
                        camera.phase == GpsSyncState.Phase.ACTIVE -> R.string.dashboard_camera_connected
                        camera.phase == GpsSyncState.Phase.RECONNECTING -> R.string.dashboard_reconnecting
                        camera.phase == GpsSyncState.Phase.STARTING -> R.string.gps_notif_connecting
                        camera.remembered -> camera.availability.label() ?: R.string.dashboard_saved
                        else -> R.string.dashboard_nearby
                    }
                    addView(text(12f,muted,false).apply { setText(subtitle) })
                    if (camera.connectOnLaunch) {
                        addView(text(12f, palette.blue, true).apply { setText(R.string.camera_auto_connect) },
                            LayoutParams(-1, -2).apply { topMargin = dp(4) })
                    }
                    if (camera.remembered) {
                        val status = context.getString(subtitle)
                        ViewCompat.setStateDescription(card, if (camera.connectOnLaunch)
                            "$status, ${context.getString(R.string.camera_auto_connect)}" else status)
                    }
                    if (camera.remembered) history(camera)?.let { summary ->
                        addView(text(13f, muted, false).apply { text = summary },
                            LayoutParams(-1, -2).apply { topMargin = dp(6) })
                    }
                }, LayoutParams(0, -2, 1f))
                card.bindControl(longAction = if (camera.remembered) ({ onManageCamera(camera.id) }) else null) {
                    onCamera(camera.id)
                }
                card.isFocusable = true
                if (camera.remembered) card.addView(button("⋮", android.graphics.Color.TRANSPARENT, ink).apply {
                    textSize = 24f
                    contentDescription = context.getString(R.string.camera_menu, camera.label)
                    bindControl { onManageCamera(camera.id) }
                }, LayoutParams(dp(48), dp(48)))
                tray.addView(card, spaced())
            }
        }
        val next = Inputs(phase, state, controlReady, scanning, controlsLocked, modeSwitch, livestreamActive)
        val controls = RemoteDashboardControls.from(next)
        scan.setText(if (scanning) R.string.scanning else R.string.dashboard_scan)
        val recording = controls.recording
        val status = when {
            !session -> R.string.dashboard_no_camera
            phase == GpsSyncState.Phase.RECONNECTING -> R.string.dashboard_reconnecting
            !connected -> R.string.gps_notif_connecting
            recording -> R.string.remote_recording
            state.preRecording -> R.string.dashboard_prerecord
            state.recording == false -> R.string.remote_idle
            else -> R.string.remote_record_unknown
        }
        if (sessionLabel.text != context.getText(status)) sessionLabel.setText(status)
        sessionLabel.setTextColor(if (recording) palette.warning else ink)
        liveBackground.setColor(if (recording) palette.recording else panel)
        val seconds = controls.elapsedSeconds
        metric.visibility = if (seconds == null) GONE else VISIBLE
        if (seconds != null) {
            metric.text = String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        }
        val unknown = context.getString(R.string.dashboard_unavailable)
        mode.text = state.mode?.takeIf { connected }
        mode.visibility = if (mode.text.isEmpty()) GONE else VISIBLE
        val details = state.shootingDetails?.takeIf { connected }
        recordingFormat.visibility = if (recording && details != null) VISIBLE else GONE
        recordingFormat.text = details
        modeTile.visibility = if (recording) GONE else VISIBLE
        quickSwitch.visibility = modeTile.visibility
        sleep.visibility = if (session && !recording && !state.preRecording) VISIBLE else GONE
        gpsSettings.visibility = modeTile.visibility
        scan.visibility = modeTile.visibility
        cameraFiles.visibility = modeTile.visibility
        shootingDetails.text = details ?: unknown
        sdRemaining.text = state.sdRemainingMb?.takeIf { connected }?.let {
            context.getString(R.string.dashboard_sd_mb, java.text.NumberFormat.getIntegerInstance().format(it))
        } ?: unknown
        val remainingText = if (!connected) null else state.remainingPhotos?.let {
            context.getString(R.string.dashboard_photos_remaining, java.text.NumberFormat.getIntegerInstance().format(it))
        } ?: state.remainingRecordingSeconds?.let {
            val time = String.format(Locale.ROOT, "%d:%02d:%02d", it / 3600, it / 60 % 60, it % 60)
            context.getString(R.string.dashboard_time_remaining, time)
        }
        remaining.text = remainingText
        remaining.visibility = if (remainingText == null) View.GONE else View.VISIBLE
        val thermalText = if (!connected) null else when (state.cameraTemperature) {
            1 -> R.string.dashboard_temp_warning
            2 -> R.string.dashboard_temp_block
            3 -> R.string.dashboard_temp_shutdown
            else -> null
        }
        thermal.visibility = if (thermalText == null) View.GONE else View.VISIBLE
        thermalText?.let(thermal::setText)
        cameraBattery.text = percent(if (connected) state.cameraBattery else null)
        phoneBattery.text = percent(phone)
        shutterStart = controls.start
        val action = when {
            !controls.start -> R.string.remote_stop
            controls.photoMode -> R.string.dashboard_photo
            else -> R.string.remote_start
        }
        if (action != shutterLabel) {
            shutter.cancelPendingInputEvents()
            shutterLabel = action
            shutter.contentDescription = context.getString(action)
            shutter.background = shutterShape(stop = !controls.start, photo = controls.photoMode)
        }
        stop.visibility = if (controls.showExplicitStop) View.VISIBLE else View.GONE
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
    private fun percent(value: Int?): String =
        value?.takeIf { it in 0..100 }?.let { context.getString(R.string.dashboard_percent,it) }
            ?: context.getString(R.string.dashboard_unavailable)
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun strip() = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun actionShape(color: Int, radius: Int) = RippleDrawable(ColorStateList.valueOf(palette.ripple),shape(color,radius),null)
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
        background = if (action == null) shape(panel, 14) else actionShape(panel, 14)
        setPadding(dp(12), dp(10), dp(12), dp(11))
        minimumHeight = dp(56)
        addView(column().apply {
            addView(text(13f, muted, true).apply { setText(title) })
            addView(value)
        }, LayoutParams(0, -2, 1f))
        if (action != null) {
            isFocusable = true
            addView(android.widget.ImageView(context).apply {
                setImageResource(R.drawable.ic_remote_chevron)
                imageTintList = ColorStateList.valueOf(palette.blue)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            ViewCompat.replaceAccessibilityAction(this,
                androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                context.getString(action)) { view, _ -> view.performClick() }
        }
    }

    private fun text(size: Float, color: Int, bold: Boolean) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface,Typeface.BOLD)
    }
    private fun shutterShape(stop: Boolean, photo: Boolean): RippleDrawable {
        val ring = shape(palette.shutterGap, 38).apply { setStroke(dp(3), palette.shutterRing) }
        val center = shape(if (photo) android.graphics.Color.WHITE else palette.shutter, if (stop) 6 else 30)
        val inset = dp(if (stop) 22 else 8)
        val face = LayerDrawable(arrayOf(ring, center)).apply {
            paddingMode = LayerDrawable.PADDING_MODE_STACK
            setLayerInset(1, inset, inset, inset, inset)
        }
        return RippleDrawable(ColorStateList.valueOf(palette.ripple), face, null)
    }

    private fun history(camera: Camera): String? {
        val saved = CameraReadings.load(context.getSharedPreferences("osmosis", Context.MODE_PRIVATE), camera.id)
        val readings = saved.filterKeys { it !in camera.freshFields }
        val active = camera.phase == GpsSyncState.Phase.ACTIVE
        val groups = linkedMapOf<Long, MutableList<String>>()
        for ((field, sample) in readings) {
            val value = sample.value
            val label = when (field) {
                Field.BATTERY -> context.getString(R.string.camera_last_battery, percent(value.toInt()))
                Field.SPACE -> context.getString(R.string.camera_last_space, context.getString(R.string.dashboard_sd_mb,
                    java.text.NumberFormat.getIntegerInstance().format(value.toLong())))
                Field.MODE, Field.FORMAT -> value
                Field.PHOTOS -> context.getString(R.string.dashboard_photos_remaining, value)
                Field.TIME_LEFT -> value.toLong().let {
                    context.getString(R.string.dashboard_time_remaining,
                        String.format(Locale.ROOT, "%d:%02d:%02d", it / 3600, it / 60 % 60, it % 60))
                }
                Field.TEMPERATURE -> context.getString(when (value) {
                    "1" -> R.string.dashboard_temp_warning
                    "2" -> R.string.dashboard_temp_block
                    "3" -> R.string.dashboard_temp_shutdown
                    else -> continue
                })
            }
            groups.getOrPut(sample.at / 60_000) { mutableListOf() }.add(label)
        }
        if (groups.isEmpty()) return if (active) null else context.getString(R.string.camera_no_data)
        val date = android.text.format.DateFormat.getDateFormat(context)
        val time = android.text.format.DateFormat.getTimeFormat(context)
        return buildString {
            append(context.getString(if (active) R.string.camera_history else R.string.camera_offline_history))
            for ((minute, values) in groups) {
                val at = java.util.Date(minute * 60_000)
                append("\n").append(date.format(at)).append(" ").append(time.format(at))
                append("\n").append(values.joinToString(" · "))
            }
        }
    }

    private fun navigation(label: Int) = button(context.getString(label), panel, ink).apply {
        val icon = context.getDrawable(R.drawable.ic_remote_chevron)?.mutate()
        icon?.setTint(palette.blue)
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, icon, null)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(8))
    }
    private fun button(label: String, color: Int, content: Int) = android.widget.Button(context).apply {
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
