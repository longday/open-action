package io.longday.openaction.ui.main

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.BatteryManager
import android.os.Bundle
import android.os.IBinder
import androidx.lifecycle.Lifecycle
import io.longday.openaction.export.ExportService
import io.longday.openaction.cameraPrefs
import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import io.longday.openaction.R
import io.longday.openaction.core.Availability
import io.longday.openaction.core.LaunchReconnect
import io.longday.openaction.rsdk.CameraLinks
import io.longday.openaction.rsdk.CameraWake
import io.longday.openaction.ui.CameraLibraryView.Recovery
import io.longday.openaction.rsdk.GpsService
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.rsdk.ModeSwitchState
import io.longday.openaction.rsdk.CameraReadings
import io.longday.openaction.ui.LogActivity
import io.longday.openaction.ui.main.LibraryNavigation.Page
import io.longday.openaction.ui.RemoteDashboardView
import java.util.Locale

internal class RemoteDashboardCoordinator(
    private val host: MainHost,
    private val cameras: CameraListCoordinator,
    private val scan: ScanCoordinator,
    private val settings: SettingsDialogs,
    private val gps: GpsSyncCoordinator,
    private val wake: CameraWakeController,
    private val stream: RtmpCoordinator,
    private val startScan: () -> Unit,
) {
    val wifiSetting = WifiSettingController(host, cameras, gps)
    private val menu = DashboardCameraMenu(host, cameras, wake, wifiSetting) { address, released ->
        if (stream.holds(address)) stream.stop(released) else {
            if (address in GpsSyncState.peers) dashboardRemote?.disconnect(address)
            released()
        }
    }
    private val recoveryRefresh = Runnable { refreshLibrary() }
    private var dashboard: RemoteDashboardView? = null
    private val navigation = LibraryNavigation()
    private val prefs = host.activity.cameraPrefs
    private val pendingTimeout = Runnable {
        if (navigation.page == Page.LIBRARY && navigation.requested != null) {
            home()
            host.toast(host.activity.getString(R.string.remote_not_sent))
        }
    }

    fun save(out: Bundle) {
        out.putBoolean("library_settings", navigation.page == Page.SETTINGS)
        if (navigation.page == Page.REMOTE) {
            out.putString("library_remote", navigation.requested)
            out.putBoolean("library_locked", !controlsUnlocked)
        }
    }

    fun restore(saved: Bundle?) {
        if (saved == null) return
        navigation.restore(saved.getBoolean("library_settings"), saved.getString("library_remote"))
        if (navigation.page == Page.REMOTE && saved.getBoolean("library_locked")) dashboard?.setTouchLocked(true)
    }

    /** Runs once, on the first return to the library. */
    var onHome: (() -> Unit)? = null

    fun home() {
        host.main.removeCallbacks(pendingTimeout)
        navigation.home()
        render()
        onHome?.invoke()
        onHome = null
    }

    fun back(): Boolean {
        if (!controlsUnlocked) {
            host.toast(host.activity.getString(R.string.dashboard_hold_unlock))
            return true
        }
        if (navigation.page == Page.LIBRARY && navigation.requested == null) return false
        home()
        return true
    }


    /** Only a new start opens Remote. After Back the library stays. */
    fun openOnLaunch() {
        val address = LaunchReconnect.opened(host.activity) ?: return
        val row = cameras.rows.firstOrNull { it.saved && it.model.gpsSync && it.mac.equals(address, true) } ?: return
        if (ExportService.holdsCamera || DownloadService.active != null || stream.holdsLink) return
        if (!GpsSyncState.locked) navigation.restore(false, row.mac)
        // Without the camera among the connected ones this would start a second connection by itself.
        else if (address in GpsSyncState.peers) host.main.post { if (host.isUiAlive) onCameraTapped(row.mac) }
    }

    fun showRemote(address: String) {
        navigation.remote(address)
        host.main.removeCallbacks(pendingTimeout)
        host.main.postDelayed(pendingTimeout, 30_000L)
        render()
    }

    fun destroy() {
        wifiSetting.close()
        host.main.removeCallbacks(positionTick)
        host.main.removeCallbacks(pendingTimeout)
        host.main.removeCallbacks(recoveryRefresh)
    }
    private var dashboardBinding = false
    private var dashboardRemote: GpsService.RemoteBinder? = null
    private val modeChanged: () -> Unit = { refreshMode() }
    private val modeExpiry = Runnable { refreshMode() }
    private val positionTick = object : Runnable {
        override fun run() {
            val view = dashboard ?: return
            if (!host.isForeground || !visible || !navigation.matchesRemote(GpsSyncState.selectedAddress) ||
                GpsSyncState.phase != GpsSyncState.Phase.ACTIVE) {
                view.renderPosition(null)
                return
            }
            view.renderPosition(remoteTarget()?.let { dashboardRemote?.sentPosition(it) })
            host.main.postDelayed(this, 1000L)
        }
    }
    private var refreshAtMs: Long? = null

    private fun modeState(target: CameraLinks.Key?): ModeSwitchState {
        val state = dashboardRemote?.modeAvailability(target) ?: ModeSwitchState.noLink
        if (state.refreshAtMs != refreshAtMs) {
            host.main.removeCallbacks(modeExpiry)
            refreshAtMs = state.refreshAtMs
            state.refreshAtMs?.let { host.main.postDelayed(modeExpiry, it - SystemClock.elapsedRealtime()) }
        }
        return state
    }

    private fun remoteTarget() = dashboardRemote?.target()?.takeIf { navigation.matchesRemote(it.address) }

    private fun refreshMode() {
        dashboard?.renderModeSetting(modeState(remoteTarget()).availability)
    }

    private fun clearRemote() {
        dashboardRemote?.modeListeners?.remove(modeChanged)
        dashboardRemote = null
        host.main.removeCallbacks(modeExpiry)
        refreshAtMs = null
    }

    private val dashboardConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            dashboardRemote = service as? GpsService.RemoteBinder
            dashboardRemote?.expireStaleReadings()
            dashboardRemote?.modeListeners?.add(modeChanged)
            render()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            clearRemote()
            render()
        }
    }

    private val actions = RemoteDashboardActions(host) { dashboardRemote }
    val remote get() = dashboardRemote
    val visible get() = dashboard?.visibility == View.VISIBLE

    /** Neither Remote nor Files is open or about to open. */
    val resting get() = visible && navigation.page != Page.REMOTE && navigation.requested == null
    val remoteAddress get() = navigation.remoteAddress
    val controlsUnlocked get() = dashboard?.controlsLocked == false
    val surfaceColor get() = dashboard?.surfaceColor
    val installed get() = dashboard != null

    fun setVisible(visible: Boolean) {
        dashboard?.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) scan.pauseWatch()
    }

    fun renderGuide() { dashboard?.let(settings::renderFirstRunGuide) }

    fun setup(root: LinearLayout): RemoteDashboardView =
        RemoteDashboardView(host.activity).also { view ->
            dashboard = view
            root.addView(view, 0, LinearLayout.LayoutParams(-1, 0, 1f))
            settings.configureDashboardOptions(view)
            view.onLockChanged = { render() }
            view.onBatteryHistory = { phone -> settings.showBatteryHistory(if (phone) null else remoteAddress) }
            view.onRetry = { remoteAddress?.let(::onCameraTapped) }
            view.onStorageHistory = settings::showStorageHistory
            view.onLog = {
                host.activity.startActivity(
                    Intent(host.activity, LogActivity::class.java))
            }
            view.onGuide = { settings.showQuickGuide(view) }
            view.onGuideSkip = { settings.dismissFirstRunGuide(view) }
            view.onPhoneLean = { settings.showPhoneLean() }
            view.onRefresh = {
                navigation.home()
                startScan()
            }
            view.onScan = {
                navigation.home()
                scan.addCamera { address ->
                    if (!visible || navigation.page != Page.LIBRARY || gps.permissionPending || stream.holdsLink) {
                        return@addCamera
                    }
                    val row = cameras.rows.firstOrNull { it.mac == address } ?: return@addCamera
                    if (row.model.gpsSync) onCameraTapped(address) else view.library.onFiles(address)
                }
            }
            view.onScanAction = { action ->
                val missing = scan.missingFiles
                if (missing != null && cameras.rows.any { it.saved && it.mac.equals(missing, true) }) {
                    view.library.onFiles(missing)
                } else scan.recover(action)
            }
            view.onBack = { back() }
            view.onSettings = {
                scan.cancelFiles()
                navigation.settings()
                render()
            }
            view.library.onRecover = { address, action ->
                val row = cameras.rows.firstOrNull { it.mac == address && it.saved && it.model.gpsSync }
                if (row == null || !host.isForeground || navigation.page != Page.LIBRARY ||
                    gps.permissionPending || recovery(address) != action) {
                    refreshLibrary()
                } else if (action == Recovery.WAKE) {
                    wake.tryWakeCamera(address)
                } else {
                    view.library.onRemote(address)
                }
            }
            view.library.onRemote = { address ->
                navigation.home()
                scan.cancelFiles()
                onCameraTapped(address)
            }
            view.library.onBattery = { settings.showBatteryHistory(it) }
            view.library.onStorage = settings::showStorageHistory
            view.library.onConnections = { address ->
                settings.showConnectionHistory(address) { stream.phaseFor(address) == GpsSyncState.Phase.ACTIVE }
            }
            view.library.onMenu = { id -> scan.cancelFiles(); menu.manage(id) }
            view.onGpsSettings = { settings.chooseGpsCadence() }
            view.onModePress = { openDialog ->
                // A tap can beat the expiry callback. Use one snapshot for feedback and choices.
                val remote = dashboardRemote
                val target = remoteTarget()
                val state = modeState(target)
                view.renderModeSetting(state.availability)
                if (!view.explainModeIfBlocked() && openDialog && target != null) {
                    settings.chooseShootingMode(target, state.choices, remote?.observedMode(target))
                }
            }
        }

    fun onShortcutCameraSeen(addr: String) {
        cameras.rows.firstOrNull { it.mac == addr && it.model.gpsSync }?.let {
            gps.onRowGps(it)
        }
    }

    private fun onCameraTapped(id: String) {
        val selected = cameras.rows.firstOrNull { it.mac == id } ?: return
        if (!selected.model.gpsSync) {
            host.toast(host.activity.getString(R.string.dashboard_unsupported))
            return
        }
        if (selected.mac.equals(GpsSyncState.selectedAddress, ignoreCase = true)) {
            showRemote(selected.mac)
            return
        }
        if (GpsSyncState.locked) {
            if (GpsSyncState.peers.size >= 2 && selected.mac.uppercase(Locale.ROOT) !in GpsSyncState.peers) {
                host.toast(host.activity.getString(R.string.dashboard_camera_limit))
                return
            }
            // The first link already owns this foreground service and its GPS permission.
            if (!GpsService.bluetoothReady(host.activity) ||
                !GpsService.start(host.activity, selected.remoteTarget(), settings.selectedGpsCadence())
            ) {
                host.toast(host.activity.getString(R.string.remote_not_sent))
            } else {
                LaunchReconnect.recovery.clear(selected.mac.uppercase(Locale.ROOT))
                showRemote(selected.mac)
                if (selected.availability == Availability.NOT_FOUND &&
                    selected.mac.uppercase(Locale.ROOT) !in GpsSyncState.peers) {
                    host.toast(host.activity.getString(R.string.saved_camera_trying_anyway, selected.name ?: selected.mac))
                }
            }
        } else {
            gps.onRowGps(selected)
        }
    }

    private fun recovery(address: String): Recovery? {
        val id = LaunchReconnect.address(address) ?: return null
        if (id in GpsSyncState.peers || !LaunchReconnect.recovery.failed(id)) return null
        return if (wake.wakeAvailable(address)) Recovery.WAKE else Recovery.RETRY
    }

    fun refreshLibrary() {
        if (navigation.page == Page.LIBRARY) render()
    }

    fun render() {
        val view = dashboard ?: return
        if (!host.isUiAlive) return
        settings.renderFirstRunGuide(view)
        val phase = GpsSyncState.phase
        val selection = GpsSyncState.selectedAddress
        val peerPhases = GpsSyncState.peers
        // Clearing a stale result rebuilds the rows and renders the dashboard again.
        if (phase == GpsSyncState.Phase.ACTIVE && scan.clearObsoleteFailure(selection)) return
        navigation.selectionChanged(selection)
        if (navigation.page == Page.REMOTE) host.main.removeCallbacks(pendingTimeout)
        else if (view.controlsLocked) {
            view.setTouchLocked(false)
            return
        }
        val pending = scan.pendingFiles ?: navigation.requested?.takeIf { navigation.page == Page.LIBRARY }
        view.showPage(navigation.page, cameras.rows.firstOrNull { it.mac.equals(pending, true) }?.let { it.name ?: it.model.name })
        val newlyKnown = cameras.rows.filter {
            !it.saved && peerPhases[it.mac.uppercase(Locale.ROOT)] == GpsSyncState.Phase.ACTIVE
        }
        newlyKnown.forEach {
            cameras.saved.save(it.mac, it.name ?: it.model.name, scan.modelIdFor(it.mac))
        }
        if (newlyKnown.isNotEmpty()) {
            cameras.rebuild()
            return
        }
        if (GpsSyncState.locked) {
            if (!dashboardBinding && host.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                dashboardBinding = host.activity.bindService(Intent(host.activity, GpsService::class.java), dashboardConnection, 0)
            }
        } else releaseBinding()
        val phone = host.activity.getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val displayed = remoteAddress ?: selection
        val otherPeer = remoteAddress != null && !navigation.matchesRemote(selection)
        val displayPhase = if (otherPeer) GpsSyncState.Phase.STOPPED else phase
        val telemetry = if (otherPeer) GpsSyncState.RemoteStatus() else GpsSyncState.remoteStatus
        val target = remoteTarget()?.takeIf { !otherPeer }
        val groupTargets = if (target == null) emptyList() else dashboardRemote?.groupTargets().orEmpty()
        actions.bind(view, selection.takeUnless { otherPeer }, target, groupTargets)
        view.renderGpsSetting(settings.gpsCadenceLabel(dashboardRemote?.effectiveGpsCadence() ?: settings.selectedGpsCadence()))
        // Association alone grants no watch slot. Both pairing paths share this foreground BLE watch.
        val launchTargets = LaunchReconnect.enabled(host.activity)
        view.renderAccess(launchTargets.isNotEmpty())
        val opened = LaunchReconnect.opened(host.activity)
        val watchTargets = mutableSetOf<String>()
        host.main.removeCallbacks(recoveryRefresh)
        var refreshAt = Long.MAX_VALUE
        val now = SystemClock.elapsedRealtime()
        view.render(cameras.rows.map {
            val address = it.mac.uppercase(Locale.ROOT)
            val enabled = it.saved && it.model.gpsSync && address in launchTargets
            if (enabled) watchTargets.add(address)
            val action = if (enabled && navigation.page == Page.LIBRARY) {
                recovery(it.mac)?.also { _ ->
                    CameraWake.recentSleep.nextChange(it.mac, now)?.let { at -> refreshAt = minOf(refreshAt, at) }
                }
            } else null
            val inLibrary = navigation.page == Page.LIBRARY && it.saved
            val readings = if (inLibrary || it.mac.equals(remoteAddress, ignoreCase = true)) CameraReadings.load(prefs, it.mac)
                else emptyMap()
            RemoteDashboardView.Camera(it.mac, it.name ?: it.model.name, it.saved, it.model.gpsSync,
                peerPhases[address], it.availability, enabled,
                dashboardRemote?.freshFields(address).orEmpty(),
                readings, action, if (inLibrary) cameras.saved.lastConnection(it.mac, readings.values) else null,
                dashboardRemote?.recording(address) == true, if (inLibrary) cameras.saved.clock(it.mac) else null,
                it.saved && it.model.export, dashboardRemote?.liveMode(address) == true, it.saved && address == opened)
        },
            displayed,
            displayPhase, telemetry, phone, target != null, scan.isScanning,
            modeState(target).availability, stream.holdsLink)
        if (refreshAt != Long.MAX_VALUE) host.main.postDelayed(recoveryRefresh, refreshAt - SystemClock.elapsedRealtime())
        view.renderHighlight(dashboardRemote?.canRequestHighlight(target) == true)
        if (remoteAddress != null && displayPhase == GpsSyncState.Phase.ACTIVE && host.isForeground && visible) {
            if (!host.main.hasCallbacks(positionTick)) positionTick.run()
        } else {
            host.main.removeCallbacks(positionTick)
            view.renderPosition(null)
        }
        val missing = scan.missingFiles?.let { address ->
            cameras.rows.firstOrNull { it.mac.equals(address, true) }?.let { it.name ?: it.model.name }
        }
        view.renderScanStatus(if (phase == GpsSyncState.Phase.STOPPED) scan.status else null, missing)
        scan.updateWatch(navigation.watchTargets(watchTargets), continuous = remoteAddress != null)
        if (host.isForeground) GpsService.prepareSearch(host.activity, settings.selectedGpsCadence())
    }

    fun releaseBinding() {
        if (dashboardBinding) host.activity.unbindService(dashboardConnection)
        dashboardBinding = false
        clearRemote()
    }
}
