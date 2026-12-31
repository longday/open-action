package io.longday.openaction.ui.main

import android.content.Intent
import androidx.appcompat.app.AlertDialog
import io.longday.openaction.R
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.LaunchReconnect
import io.longday.openaction.export.CameraHttp
import io.longday.openaction.export.ExportService
import io.longday.openaction.export.ExportStore
import io.longday.openaction.export.Scenario
import io.longday.openaction.export.WifiSource
import io.longday.openaction.net.ParkedCamera
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.ui.ExportActivity
import java.util.Locale

/** Opens the camera the same way as Files, then hands the connection to the export. */
internal class ExportCoordinator(
    private val host: MainHost,
    private val nav: MainNavigation,
    private val cameras: CameraListCoordinator,
    private val connection: ConnectionCoordinator,
    private val storage: MediaStorageResolver,
    private val gps: GpsSyncCoordinator,
) {
    /** Takes the address and whether Remote has just released the camera. False when it cannot be opened now, with the reason on screen. */
    lateinit var openFiles: (String, Boolean) -> Boolean
    private var pending: Pair<Scenario, String>? = null

    /** The camera whose Remote was disconnected for the export. */
    private var released: String? = null

    /** Returns whether [intent] asked for a scenario. */
    fun request(intent: Intent): Boolean {
        val scenario = ExportStore(host.activity).scenario(intent.getStringExtra(ExportActivity.SCENARIO)) ?: return false
        // The activity can be created again with the same intent.
        intent.removeExtra(ExportActivity.SCENARIO)
        val saved = cameras.rows.filter { it.saved && it.model.export }
        val asked = saved.firstOrNull { it.mac.equals(intent.getStringExtra(ExportActivity.CAMERA), true) } ?: saved.singleOrNull()
        when {
            asked != null -> open(scenario, asked.mac)
            saved.isEmpty() -> host.toast(host.activity.getString(R.string.export_no_camera))
            else -> AlertDialog.Builder(host.activity).setTitle(R.string.export_choose_camera)
                .setItems(saved.map { it.name ?: it.model.name }.toTypedArray()) { _, index -> open(scenario, saved[index].mac) }
                .setNegativeButton(R.string.cancel, null).show()
        }
        return true
    }

    private fun open(scenario: Scenario, address: String, justReleased: Boolean = false) {
        pending = null
        if (!GpsSyncState.locked) {
            if (openFiles(address, justReleased)) pending = scenario to address
            return
        }
        // Remote may connect by itself.
        if (gps.release { open(scenario, address, justReleased = true) }) released = address
    }

    fun cancel() {
        pending = null
        allowRemote()
    }

    /** Remote may connect by itself again. */
    private fun allowRemote() {
        released?.let { LaunchReconnect.presence.clear(it.uppercase(Locale.ROOT)) }
        released = null
    }

    /** The camera listed its first [files]. Returns whether the export took the connection. */
    fun take(files: List<CameraFile>): Boolean {
        val (scenario, address) = pending ?: return false
        pending = null
        if (ExportService.active) return false
        val session = connection.datalink() ?: return false
        var source: WifiSource? = null
        val lease = connection.detachTransfer { source?.lost = true } ?: return false
        val opened = WifiSource(session, files, CameraHttp(CAMERA), storage::applyStorageAndSort) {
            if (source?.lost == true) lease.close() else ParkedCamera.keep(lease)
        }
        source = opened
        ExportService.start(host.activity, scenario, opened, address, gps.remoteFor(address))
        allowRemote()
        // Bluetooth is released here. The session keeps the camera's Wi-Fi awake.
        nav.showSelector()
        ExportActivity.open(host.activity, address)
        return true
    }

    private companion object {
        const val CAMERA = "192.168.2.1"
    }
}
