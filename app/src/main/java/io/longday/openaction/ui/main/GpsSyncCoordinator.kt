package io.longday.openaction.ui.main

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.longday.openaction.R
import io.longday.openaction.core.Availability
import io.longday.openaction.core.LaunchReconnect
import io.longday.openaction.export.ExportService
import io.longday.openaction.net.ParkedCamera
import io.longday.openaction.rsdk.CameraProbe
import io.longday.openaction.rsdk.GpsCadence
import io.longday.openaction.rsdk.GpsService
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.rsdk.GpsSyncState.FailureKind
import io.longday.openaction.rsdk.RemoteCameraTarget
import io.longday.openaction.ui.CamRow

internal class GpsSyncCoordinator(
    private val host: MainHost,
    savedInstanceState: Bundle?,
    private val roster: CameraRoster,
    private val settings: SettingsDialogs,
    private val guards: RowGuards,
    private val stream: RtmpCoordinator,
    private val events: Events,
) {
    class Events(
        val stateChanged: () -> Unit,
        val teardown: () -> Unit,
        val remoteStarted: (String) -> Unit,
        val anyRecording: () -> Boolean,
    )

    private var pendingGpsTarget: RemoteCameraTarget? = null
    private var gpsCadenceAtPermissionRequest: GpsCadence? = null
    val permissionPending get() = pendingGpsTarget != null
    private val launchReconnect = LaunchReconnect.Once(
        savedInstanceState?.getString("launch_reconnect_process") == LaunchReconnect.processMarker &&
            savedInstanceState?.getBoolean("launch_reconnect_consumed") == true,
    )

    private val gpsStateListener = GpsSyncState.Listener { _, _ ->
        host.main.post { events.stateChanged() }
    }

    private val retryDialogs = mutableMapOf<String, AlertDialog>()

    private val failureListener = GpsSyncState.FailureListener { failure ->
        host.main.postDelayed({
            if (!host.isUiAlive) return@postDelayed
            val message = when (failure.kind) {
                FailureKind.FOREGROUND_DENIED -> host.activity.getString(R.string.gps_failed_foreground_denied)
                FailureKind.FOREGROUND_NOT_ALLOWED -> host.activity.getString(R.string.gps_failed_foreground_not_allowed)
                FailureKind.BLUETOOTH_UNAVAILABLE -> host.activity.getString(R.string.dashboard_reconnect_bluetooth_unavailable)
                FailureKind.CONNECT_FAILED -> host.activity.getString(R.string.gps_failed_connect, failure.cameraName)
                FailureKind.LINK_LOST -> host.activity.getString(R.string.gps_failed_link_lost, failure.cameraName)
                FailureKind.LOCATION_UNAVAILABLE -> host.activity.getString(R.string.gps_failed_location_unavailable)
            }
            val target = failure.retryTarget
            if (target == null) {
                host.toast(message)
            } else if (target.address !in GpsSyncState.peers) {
                retryDialogs.remove(target.address)?.dismiss()
                retryDialogs[target.address] = host.showBleSetupFailure(message) {
                    if (target.address !in GpsSyncState.peers) startGpsMode(target)
                }.apply { setOnDismissListener { retryDialogs.remove(target.address, this) } }
            }
        }, retryDialogs, 0L)
    }

    fun attach() {
        // Registering re-delivers the current phase immediately, so returning to the app restores the
        // lockout if a GPS link is still bound.
        GpsSyncState.addListener(gpsStateListener)
        GpsSyncState.addFailureListener(failureListener)
    }

    fun detach() {
        GpsSyncState.removeListener(gpsStateListener)
        GpsSyncState.removeFailureListener(failureListener)
        host.main.removeCallbacksAndMessages(retryDialogs)
        retryDialogs.values.forEach { it.dismiss() }
        retryDialogs.clear()
    }

    fun onPostResume(remoteAddress: String?) {
        if (!launchReconnect.consume() || host.activity.isFinishing || GpsSyncState.locked ||
            LaunchHooks.read(IntentExtras(host.activity.intent)).special) return
        connectEnabled(null, remoteAddress)
    }

    fun connectEnabled(seen: Set<String>?, remoteAddress: String?) {
        if (ExportService.holdsCamera || ParkedCamera.held) return
        val eligible = roster.rows.filter {
            it.saved && it.model.gpsSync && (remoteAddress == null || it.mac.equals(remoteAddress, true))
        }
            .mapNotNull { row -> LaunchReconnect.address(row.mac)?.let { it to row.remoteTarget().copy(address = it) } }
            .toMap()
        val enabled = LaunchReconnect.enabled(host.activity)
        val ids = LaunchReconnect.presence.eligible(eligible.keys.toList(), enabled, seen)
        if (ids.isEmpty()) {
            if (seen != null) probe(LaunchReconnect.targets(eligible.keys.toList(), enabled), seen, remoteAddress)
            return
        }
        if (!GpsService.bluetoothReady(host.activity)) {
            host.toast(host.activity.getString(R.string.dashboard_reconnect_bluetooth_unavailable))
            return
        }
        if (!GpsService.startOnLaunch(host.activity, ids.map(eligible::getValue), settings.selectedGpsCadence())) {
            host.toast(host.activity.getString(R.string.remote_not_sent))
        }
    }

    /**
     * For an export that has to give the camera back to Remote without this screen. Null when Remote never
     * connected to it: the camera would ask for approval in the middle of a recording.
     */
    fun remoteFor(address: String): ExportService.Remote? =
        roster.rows.firstOrNull { it.saved && it.model.gpsSync && it.mac.equals(address, true) && roster.saved.remoteKnown(it.mac) }?.let { row ->
            LaunchReconnect.address(row.mac)?.let { ExportService.Remote(row.remoteTarget().copy(address = it), settings.selectedGpsCadence()) }
        }

    private fun probe(targets: List<String>, seen: Set<String>, remoteAddress: String?) {
        val address = LaunchReconnect.presence.toProbe(targets, seen) ?: return
        CameraProbe.start(host.activity.applicationContext, address, ::logLine) {
            LaunchReconnect.presence.clear(address)
            if (host.isUiAlive && host.isForeground && !GpsSyncState.locked) connectEnabled(setOf(address), remoteAddress)
        }
    }

    fun save(outState: Bundle) {
        outState.putString("launch_reconnect_process", LaunchReconnect.processMarker)
        outState.putBoolean("launch_reconnect_consumed", launchReconnect.consumed)
    }

    /** Connect over R-SDK (BLE only, no WiFi) via the foreground service. */
    fun onRowGps(r: CamRow) {
        if (!r.model.gpsSync) return   // the row only offers it on R-SDK models; belt and braces
        if (guards.exportHoldsCamera()) return
        if (GpsSyncState.locked) {
            host.toast(host.activity.getString(R.string.gps_active_select_blocked))
            return
        }
        if (r.device == null && !r.saved) {
            guards.notInRange(r)
            return
        }
        // A livestream holds the BLE link GPS sync needs: starting GPS ends it, so ask rather than cut it.
        if (stream.holdsLink) {
            AlertDialog.Builder(host.activity)
                .setTitle(R.string.rtmp_stop_for_gps_title)
                .setMessage(R.string.rtmp_stop_for_gps_message)
                .setPositiveButton(R.string.rtmp_stop_button) { _, _ -> startGpsMode(r.remoteTarget()) }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        startGpsMode(r.remoteTarget())
    }

    /** Remote holds the camera's only Bluetooth connection, so ask before giving it to Files or a stream. */
    fun offerRelease(question: Int, then: () -> Unit) {
        AlertDialog.Builder(host.activity)
            .setMessage(question)
            .setPositiveButton(R.string.remote_disconnect) { _, _ -> release(then) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Disconnects Remote, then runs [then]. Returns false, with the reason on screen, while any camera records. */
    fun release(then: () -> Unit): Boolean {
        // Stopping disconnects every camera, not only the selected one.
        if (events.anyRecording()) {
            host.toast(host.activity.getString(R.string.remote_unavailable_recording))
            return false
        }
        GpsSyncState.addListener(object : GpsSyncState.Listener {
            override fun onGpsSyncState(phase: GpsSyncState.Phase, cameraName: String?) {
                if (phase != GpsSyncState.Phase.STOPPED) return
                GpsSyncState.removeListener(this)
                host.main.post { if (host.isUiAlive) then() }
            }
        })
        GpsService.stop(host.activity)
        return true
    }

    /** Start the R-SDK GPS-sync foreground service for [mac], requesting location/notification perms first. */
    private fun startGpsMode(camera: RemoteCameraTarget, promptPermissions: Boolean = true) {
        // Retry dialogs and permission results can outlive the check in onRowGps.
        if (guards.exportHoldsCamera()) return
        val (mac, name) = camera
        val permissions = mutableListOf<String>()
        val cadence = settings.selectedGpsCadence()
        if (promptPermissions && Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(host.activity, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (promptPermissions && cadence.hertz != 0 && ContextCompat.checkSelfPermission(host.activity, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (promptPermissions && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(host.activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        if (permissions.isNotEmpty()) {
            pendingGpsTarget = camera
            gpsCadenceAtPermissionRequest = cadence
            ActivityCompat.requestPermissions(host.activity, permissions.toTypedArray(), MainRequestCodes.REQ_GPS_PERMS)
            return
        }
        if (!GpsService.bluetoothReady(host.activity)) {
            host.toast(host.activity.getString(R.string.dashboard_reconnect_bluetooth_unavailable))
            return
        }
        if (stream.holdsLink) {
            stream.stop { startGpsMode(camera, promptPermissions = false) }
            return
        }
        logLine("GPS sync: connecting R-SDK")
        events.teardown()
        if (!GpsService.start(host.activity, camera, cadence)) {
            host.toast(host.activity.getString(R.string.remote_not_sent))
            return
        }
        LaunchReconnect.address(mac)?.let(LaunchReconnect.recovery::clear)
        events.remoteStarted(mac)
        val availability = roster.rows.firstOrNull { it.mac.equals(mac, ignoreCase = true) }?.availability
        val message = if (availability == Availability.NOT_FOUND) R.string.saved_camera_trying_anyway
            else R.string.dashboard_link_starting
        Toast.makeText(host.activity, host.activity.getString(message, name), Toast.LENGTH_LONG).show()
    }

    fun onPermissionResult() {
        val target = pendingGpsTarget; pendingGpsTarget = null
        val cadence = gpsCadenceAtPermissionRequest; gpsCadenceAtPermissionRequest = null
        if (target != null && cadence == settings.selectedGpsCadence()) {
            startGpsMode(target, promptPermissions = false)
        }
    }
}
