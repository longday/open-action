package io.longday.openaction.ui.main

import io.longday.openaction.cameraPrefs
import android.bluetooth.BluetoothDevice
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import io.longday.openaction.R
import io.longday.openaction.ble.Brand
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.core.Availability
import io.longday.openaction.core.LaunchReconnect
import io.longday.openaction.core.TapOutcome
import io.longday.openaction.core.availability
import io.longday.openaction.core.tapOutcome
import io.longday.openaction.core.SavedCameras
import io.longday.openaction.rsdk.CameraWake
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.rsdk.RemoteCameraTarget
import io.longday.openaction.ui.CamRow
import io.longday.openaction.ui.CameraListAdapter
import io.longday.openaction.ui.CameraShortcuts
import java.util.Locale

internal interface CameraRoster {
    val rows: List<CamRow>
    val saved: SavedCameras
}

internal fun CamRow.remoteTarget() = RemoteCameraTarget(mac, name ?: mac, model.rsdkDeviceId)

internal class CameraListCoordinator(
    private val host: MainHost,
    cameraList: RecyclerView,
    rescan: View,
    private val scan: ScanResults,
    private val guards: RowGuards,
    private val routes: Routes,
) : CameraListAdapter.Actions, CameraRoster {
    class Routes(
        val scan: () -> Unit,
        val connect: (BluetoothDevice) -> Unit,
        val livestream: (CamRow) -> Unit,
        val gps: (CamRow) -> Unit,
        val renderDashboard: () -> Unit,
        val updateScanStatus: (List<CamRow>, List<CamRow>) -> Unit,
    )

    override val saved = SavedCameras(host.activity.cameraPrefs)
    private var camRows: List<CamRow> = emptyList()
    override val rows get() = camRows
    private val cameraAdapter = CameraListAdapter(this)

    init {
        rescan.setOnClickListener { routes.scan() }
        cameraList.layoutManager = LinearLayoutManager(host.activity)
        cameraList.adapter = cameraAdapter
        // Rebind a changed row in place: the default cross-fade swaps in a second view, which would
        // drop a swipe in progress.
        (cameraList.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        // A scroll closes the open row, so a half-uncovered menu doesn't ride off with the list.
        cameraList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) cameraAdapter.closeOpen()
            }
        })
    }

    fun lock(locked: Boolean, liveMac: String?) {
        cameraAdapter.locked = locked
        cameraAdapter.liveMac = liveMac
    }

    /** Selector list: saved cameras first (📶 in range / 🚫 not), then newly-scanned ones tagged NEW. */
    fun rebuild() {
        val scanned = scan.all()
        val byMac = scanned.associateBy { it.device.address }
        val saved = this.saved.all()
        val savedMacs = saved.mapTo(HashSet()) { it.mac }
        val savedRows = saved.map { e ->
            val c = byMac[e.mac]
            CamRow(e.mac, this.saved.alias(e.mac) ?: c?.name ?: e.name,
                c?.model ?: CameraModel.resolve(e.modelId.takeIf { it >= 0 }, e.name, Brand.of(e.mac, e.name, djiCid = e.modelId >= 0)),
                inRange = c != null, saved = true, device = c?.device,
                availability = availability(c != null, scan.scanPhase))
        }
        val newRows = scanned.filter { it.device.address !in savedMacs }.map { c ->
            CamRow(c.device.address, c.name, c.model, inRange = true, saved = false, device = c.device,
                availability = Availability.IN_RANGE)
        }
        camRows = savedRows + newRows
        cameraAdapter.submit(camRows)
        routes.updateScanStatus(savedRows, newRows)
        routes.renderDashboard()
    }

    override fun onTap(r: CamRow) {
        if (guards.sessionBlocked()) return
        when (tapOutcome(r.availability)) {
            TapOutcome.CONNECT -> routes.connect(checkNotNull(r.device))
            TapOutcome.SEARCHING -> host.toast(host.activity.getString(R.string.saved_camera_searching_toast, r.name ?: r.mac))
            TapOutcome.EXPLAIN -> guards.notInRange(r)
        }
    }

    override fun onLivestream(r: CamRow) = routes.livestream(r)
    override fun onGpsSync(r: CamRow) = routes.gps(r)

    /** Swipe menu → Delete: confirm first. The row stays open behind the dialog; any way out but Delete closes it. */
    override fun onDelete(r: CamRow) {
        AlertDialog.Builder(host.activity)
            .setTitle(host.activity.getString(R.string.delete_camera_title, r.name ?: r.model.name))
            .setMessage(R.string.delete_camera_message)
            .setPositiveButton(R.string.delete) { _, _ -> forgetCamera(r) }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { cameraAdapter.closeOpen() }
            .show()
            .getButton(AlertDialog.BUTTON_POSITIVE)
            .setTextColor(ContextCompat.getColor(host.activity, R.color.osmo_danger))
    }

    /**
     * Forget a saved camera: its entry, its Wi-Fi password and its launcher shortcut. The row slides out
     * before the list closes the gap; a camera still in range comes straight back as NEW, since the
     * scan still sees it.
     */
    private fun forgetCamera(r: CamRow) {
        if (r.mac.uppercase(Locale.ROOT) in GpsSyncState.peers) return
        LaunchReconnect.disable(host.activity, listOf(r.mac))
        CameraWake.recentSleep.clear(r.mac)
        saved.remove(r.mac)
        host.activity.cameraPrefs.edit { remove("pass_${r.mac}") }
        logLine("Forgot ${r.name ?: r.mac}")
        CameraShortcuts.refresh(host.activity)   // drop it from the launcher shortcuts too
        cameraAdapter.dismissOpen { rebuild() }
    }
}
