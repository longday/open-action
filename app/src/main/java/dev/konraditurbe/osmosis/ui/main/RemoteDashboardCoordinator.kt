package dev.konraditurbe.osmosis.ui.main

import android.view.View
import android.widget.LinearLayout
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.rsdk.GpsService
import dev.konraditurbe.osmosis.rsdk.GpsSyncState
import dev.konraditurbe.osmosis.ui.CamRow
import dev.konraditurbe.osmosis.ui.RemoteDashboardView

internal class RemoteDashboardCoordinator(
    private val host: MainHost,
    private val cameras: CameraListCoordinator,
    private val scan: ScanResults,
    private val settings: SettingsDialogs,
    private val gps: GpsSyncCoordinator,
    private val menu: DashboardCameraMenu,
    private val startScan: () -> Unit,
) {
    private var dashboard: RemoteDashboardView? = null
    private var dashboardSelected: CamRow? = null
    private var dashboardBinding = false
    private var dashboardRemote: GpsService.RemoteBinder? = null
    private val dashboardConnection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName, service: android.os.IBinder) {
            dashboardRemote = service as? GpsService.RemoteBinder
            render()
        }
        override fun onServiceDisconnected(name: android.content.ComponentName) {
            dashboardRemote = null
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

    fun setup(root: LinearLayout, selectorGroup: View) {
        dashboard = RemoteDashboardView(host.activity).also { view ->
            root.addView(view, 0, android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
            settings.configureDashboardOptions(view)
            view.onLockChanged = { render() }
            view.onRemoteSettings = { settings.showDashboardOptions(view) }
            view.onBatteryHistory = { settings.showBatteryHistory() }
            view.onGuide = { settings.showQuickGuide(view) }
            view.onGuideSkip = { settings.dismissFirstRunGuide(view) }
            view.onPhoneLean = { settings.showPhoneLean() }
            view.onScan = { startScan() }
            view.onCamera = ::onCameraTapped
            view.onManageCamera = { id -> menu.manage(id) }
            view.onGpsSettings = { settings.chooseGpsCadence() }
            view.onMode = { settings.chooseShootingMode() }
        }
        selectorGroup.visibility = View.GONE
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
            if (!GpsService.bluetoothReady(host.activity) || !runCatching {
                    GpsService.start(host.activity, selected.remoteTarget(), settings.selectedGpsCadence())
                }.isSuccess) host.toast(host.activity.getString(R.string.remote_not_sent))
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
        view.renderHighlight(dashboardRemote?.canRequestHighlight(target) == true)
        view.renderModeSetting(dashboardRemote?.modeChoices(target)?.isNotEmpty() == true)
        view.renderGpsSetting(settings.gpsCadenceLabel(dashboardRemote?.effectiveGpsCadence() ?: settings.selectedGpsCadence()), !GpsSyncState.locked)
        view.render(cameras.rows.map {
            RemoteDashboardView.Camera(it.mac, it.name ?: it.model.name, it.saved, it.model.gpsSync,
                peerPhases[it.mac.uppercase(java.util.Locale.ROOT)])
        },
            selection ?: dashboardSelected?.mac?.takeIf { phase != GpsSyncState.Phase.STOPPED },
            phase, GpsSyncState.remoteStatus, phone, target != null, scan.isScanning)
    }

    fun releaseBinding() {
        if (dashboardBinding) host.activity.unbindService(dashboardConnection)
        dashboardBinding = false
        dashboardRemote = null
    }
}
