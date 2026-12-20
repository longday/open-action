package dev.konraditurbe.osmosis.ui.main

import androidx.appcompat.app.AlertDialog
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.rsdk.CameraLinks
import dev.konraditurbe.osmosis.rsdk.GpsService
import dev.konraditurbe.osmosis.rsdk.GpsSyncState

internal class CameraRemoteDialog(private val host: MainHost) {
    private var cameraRemoteDialog: AlertDialog? = null

    fun show() {
        if (cameraRemoteDialog?.isShowing == true) return
        var remote: GpsService.RemoteBinder? = null
        var dialogTarget: CameraLinks.Key? = null
        val dlg = AlertDialog.Builder(host.activity)
            .setTitle(GpsSyncState.cameraName ?: host.activity.getString(R.string.the_camera))
            .setMessage("")
            .setPositiveButton(R.string.remote_start, null)
            .setNegativeButton(R.string.remote_stop, null)
            .setNeutralButton(R.string.remote_disconnect) { _, _ -> GpsService.stop(host.activity) }
            .create()
        fun render() {
            val state = GpsSyncState.remoteStatus
            val active = GpsSyncState.phase == GpsSyncState.Phase.ACTIVE
            val recording = when (state.recording) {
                true -> host.activity.getString(R.string.remote_recording)
                false -> host.activity.getString(R.string.remote_idle)
                null -> host.activity.getString(R.string.remote_record_unknown)
            }
            dlg.setMessage(host.activity.getString(R.string.remote_status, state.mode ?: "—", recording))
            if (dialogTarget == null) dialogTarget = remote?.target()
            val canSend = active && dialogTarget != null && dialogTarget == remote?.target()
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = canSend
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = canSend
        }
        val conn = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName, service: android.os.IBinder) {
                remote = service as? GpsService.RemoteBinder
                render()
            }
            override fun onServiceDisconnected(name: android.content.ComponentName) {
                remote = null
                render()
            }
        }
        val watch = GpsSyncState.Listener { phase, _ ->
            if (phase == GpsSyncState.Phase.STOPPED) dlg.dismiss() else render()
        }
        dlg.show()
        cameraRemoteDialog = dlg
        fun request(start: Boolean) {
            val sent = dialogTarget?.let { remote?.request(it, start) } == true
            host.toast(host.activity.getString(if (sent) R.string.remote_queued else R.string.remote_not_sent))
        }
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { request(true) }
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { request(false) }
        val bound = host.activity.bindService(android.content.Intent(host.activity, GpsService::class.java), conn, 0)
        dlg.setOnDismissListener {
            cameraRemoteDialog = null
            GpsSyncState.removeListener(watch)
            if (bound) host.activity.unbindService(conn)
        }
        GpsSyncState.addListener(watch)
    }

    fun dismiss() { cameraRemoteDialog?.dismiss() }
}
