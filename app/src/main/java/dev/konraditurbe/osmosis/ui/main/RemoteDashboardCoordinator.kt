package dev.konraditurbe.osmosis.ui.main

import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.core.Availability
import dev.konraditurbe.osmosis.core.LaunchReconnect
import dev.konraditurbe.osmosis.rsdk.CameraLinks
import dev.konraditurbe.osmosis.rsdk.GpsService
import dev.konraditurbe.osmosis.rsdk.GpsSyncState
import dev.konraditurbe.osmosis.rsdk.ModeSwitchState
import dev.konraditurbe.osmosis.ui.CamRow
import dev.konraditurbe.osmosis.ui.RemoteDashboardView

internal class RemoteDashboardCoordinator(
    private val host: MainHost,
    private val cameras: CameraListCoordinator,
    private val scan: ScanResults,
    private val settings: SettingsDialogs,
    private val gps: GpsSyncCoordinator,
    private val menu: DashboardCameraMenu,
    private val stream: RtmpCoordinator,
    private val startScan: () -> Unit,
) {
    private var dashboard: RemoteDashboardView? = null
    private var dashboardSelected: CamRow? = null
    private var dashboardBinding = false
    private var dashboardRemote: GpsService.RemoteBinder? = null
    private val modeChanged: () -> Unit = { refreshMode() }
    private val modeExpiry = Runnable { refreshMode() }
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

    private fun refreshMode() {
        dashboard?.renderModeSetting(modeState(dashboardRemote?.target()).availability)
    }

    private fun clearRemote() {
        dashboardRemote?.modeListeners?.remove(modeChanged)
        dashboardRemote = null
        host.main.removeCallbacks(modeExpiry)
        refreshAtMs = null
    }

    private val dashboardConnection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName, service: android.os.IBinder) {
            dashboardRemote = service as? GpsService.RemoteBinder
            dashboardRemote?.modeListeners?.add(modeChanged)
            render()
        }
        override fun onServiceDisconnected(name: android.content.ComponentName) {
            clearRemote()
            render()
        }
    }

    private val actions = RemoteDashboardActions(host) { dashboardRemote }
    val remote get() = dashboardRemote
    val visible get() = dashboard?.visibility == View.VISIBLE
    val controlsUnlocked get() = dashboard?.controlsLocked == false
    val surfaceColor get() = dashboard?.surfaceColor
    val installed get() = dashboard != null

    fun setVisible(visible: Boolean) {
        dashboard?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun renderGuide() { dashboard?.let(settings::renderFirstRunGuide) }

    fun setup(root: LinearLayout): RemoteDashboardView =
        RemoteDashboardView(host.activity).also { view ->
            dashboard = view
            root.addView(view, 0, android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
            settings.configureDashboardOptions(view)
            view.onLockChanged = { render() }
            view.onBatteryHistory = settings::showBatteryHistory
            view.onStorageHistory = settings::showStorageHistory
            view.onGuide = { settings.showQuickGuide(view) }
            view.onGuideSkip = { settings.dismissFirstRunGuide(view) }
            view.onPhoneLean = { settings.showPhoneLean() }
            view.onScan = { startScan() }
            view.onScanAction = scan::recover
            view.onCamera = ::onCameraTapped
            view.onManageCamera = { id -> menu.manage(id) }
            view.onGpsSettings = { settings.chooseGpsCadence() }
            view.onModePress = { openDialog ->
                // A tap can beat the expiry callback. Use one snapshot for feedback and choices.
                val remote = dashboardRemote
                val target = remote?.target()
                val state = modeState(target)
                view.renderModeSetting(state.availability)
                if (!view.explainModeIfBlocked() && openDialog && target != null) {
                    settings.chooseShootingMode(target, state.choices, remote.observedMode(target))
                }
            }
        }

    fun onShortcutCameraSeen(addr: String) {
        cameras.rows.firstOrNull { it.mac == addr && it.model.gpsSync }?.let {
            dashboardSelected = it
            gps.onRowGps(it)
        }
    }

    private fun onCameraTapped(id: String) {
        val selected = cameras.rows.firstOrNull { it.mac == id } ?: return
        if (!selected.model.gpsSync) {
            host.toast(host.activity.getString(R.string.dashboard_unsupported))
            return
        }
        if (GpsSyncState.locked) {
            if (GpsSyncState.peers.size >= 2 && selected.mac.uppercase(java.util.Locale.ROOT) !in GpsSyncState.peers) {
                host.toast(host.activity.getString(R.string.dashboard_camera_limit))
                return
            }
            // The first link already owns this foreground service and its GPS permission.
            if (!GpsService.bluetoothReady(host.activity) ||
                !GpsService.start(host.activity, selected.remoteTarget(), settings.selectedGpsCadence())
            ) {
                host.toast(host.activity.getString(R.string.remote_not_sent))
            } else if (selected.availability == Availability.NOT_FOUND &&
                selected.mac.uppercase(java.util.Locale.ROOT) !in GpsSyncState.peers) {
                host.toast(host.activity.getString(R.string.saved_camera_trying_anyway, selected.name ?: selected.mac))
            }
        } else {
            dashboardSelected = selected
            gps.onRowGps(selected)
        }
    }

    fun render() {
        val view = dashboard ?: return
        if (!host.isUiAlive) return
        settings.renderFirstRunGuide(view)
        val phase = GpsSyncState.phase
        val selection = GpsSyncState.selectedAddress
        val peerPhases = GpsSyncState.peers
        val newlyKnown = cameras.rows.filter {
            !it.saved && peerPhases[it.mac.uppercase(java.util.Locale.ROOT)] == GpsSyncState.Phase.ACTIVE
        }
        newlyKnown.forEach {
            cameras.saved.save(it.mac, it.name ?: it.model.name, scan.modelIdFor(it.mac))
        }
        if (newlyKnown.isNotEmpty()) {
            cameras.rebuild()
            return
        }
        if (GpsSyncState.locked) {
            if (!dashboardBinding && host.activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                dashboardBinding = host.activity.bindService(android.content.Intent(host.activity, GpsService::class.java), dashboardConnection, 0)
            }
        } else releaseBinding()
        val phone = host.activity.getSystemService(android.os.BatteryManager::class.java)
            ?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val target = dashboardRemote?.target()
        val groupTargets = dashboardRemote?.groupTargets().orEmpty()
        actions.bind(view, selection, target, groupTargets)
        view.renderGpsSetting(settings.gpsCadenceLabel(dashboardRemote?.effectiveGpsCadence() ?: settings.selectedGpsCadence()))
        val launchTargets = LaunchReconnect.enabled(host.activity)
        view.render(cameras.rows.map {
            RemoteDashboardView.Camera(it.mac, it.name ?: it.model.name, it.saved, it.model.gpsSync,
                peerPhases[it.mac.uppercase(java.util.Locale.ROOT)], it.availability,
                it.saved && it.model.gpsSync && LaunchReconnect.address(it.mac) in launchTargets,
                dashboardRemote?.freshFields(it.mac.uppercase(java.util.Locale.ROOT)).orEmpty())
        },
            selection ?: dashboardSelected?.mac?.takeIf { phase != GpsSyncState.Phase.STOPPED },
            phase, GpsSyncState.remoteStatus, phone, target != null, scan.isScanning,
            modeState(target).availability, stream.holdsLink)
        view.renderHighlight(dashboardRemote?.canRequestHighlight(target) == true)
        view.renderScanStatus(if (phase == GpsSyncState.Phase.STOPPED) scan.status else null)
    }

    fun releaseBinding() {
        if (dashboardBinding) host.activity.unbindService(dashboardConnection)
        dashboardBinding = false
        clearRemote()
    }
}
