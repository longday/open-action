package io.longday.openaction.ui.main

import android.content.Intent
import androidx.appcompat.app.AlertDialog
import io.longday.openaction.R
import io.longday.openaction.core.CameraFile
import io.longday.openaction.export.CameraHttp
import io.longday.openaction.export.ExportService
import io.longday.openaction.export.ExportStore
import io.longday.openaction.export.Scenario
import io.longday.openaction.export.WifiSource
import io.longday.openaction.ui.ExportActivity

/** Opens the camera the same way as Files, then hands the connection to the export. */
internal class ExportCoordinator(
    private val host: MainHost,
    private val nav: MainNavigation,
    private val cameras: CameraListCoordinator,
    private val connection: ConnectionCoordinator,
    private val storage: MediaStorageResolver,
) {
    /** False when the camera cannot be opened now. The reason is already on screen. */
    lateinit var openFiles: (String) -> Boolean
    private var pending: Scenario? = null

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

    private fun open(scenario: Scenario, address: String) {
        pending = null
        if (openFiles(address)) pending = scenario
    }

    fun cancel() {
        pending = null
    }

    /** The camera listed its first [files]. Returns whether the export took the connection. */
    fun take(files: List<CameraFile>): Boolean {
        val scenario = pending ?: return false
        pending = null
        if (ExportService.active) return false
        val session = connection.datalink() ?: return false
        var source: WifiSource? = null
        val lease = connection.detachTransfer { source?.lost = true } ?: return false
        val opened = WifiSource(session, files, CameraHttp(CAMERA), storage::applyStorageAndSort, lease::close)
        source = opened
        ExportService.start(host.activity, scenario, opened)
        // Bluetooth is released here. The session keeps the camera's Wi-Fi awake.
        nav.showSelector()
        ExportActivity.open(host.activity, null)
        return true
    }

    private companion object {
        const val CAMERA = "192.168.2.1"
    }
}
