package io.longday.openaction.ui.main

import android.os.SystemClock
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import io.longday.openaction.R
import io.longday.openaction.ble.CameraWakeAdvertiser
import io.longday.openaction.rsdk.CameraWake

internal class CameraWakeController(private val host: MainHost) {
    private val wakeAdvertiser by lazy { CameraWakeAdvertiser(host.activity) }
    private val wakePermission = host.activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // An OS callback never transmits to the last camera; the user chooses the target again.
        if (host.isForeground) host.toast(host.activity.getString(
            if (CameraWakeAdvertiser.permissions(host.activity).isEmpty()) R.string.wake_retry_after_permission
            else R.string.wake_permission_required))
    }

    private lateinit var roster: CameraRoster
    private lateinit var busy: (Boolean) -> BusySnapshot

    fun bind(roster: CameraRoster, busy: (Boolean) -> BusySnapshot) {
        this.roster = roster
        this.busy = busy
    }

    fun cancel() = wakeAdvertiser.cancel()

    fun wakeAvailable(address: String): Boolean {
        val ready = CameraWake.recentSleep.ready(address, SystemClock.elapsedRealtime())
        return !busy(ready).blocksWake()
    }

    fun tryWakeCamera(address: String) {
        if (!wakeAvailable(address) || roster.saved.all().none { it.mac == address }) return
        AlertDialog.Builder(host.activity).setTitle(R.string.wake_title)
            .setMessage(R.string.wake_explanation)
            .setPositiveButton(R.string.wake_try) { _, _ ->
                if (!wakeAvailable(address) || roster.saved.all().none { it.mac == address }) return@setPositiveButton
                val permissions = CameraWakeAdvertiser.permissions(host.activity)
                if (permissions.isNotEmpty()) wakePermission.launch(permissions)
                else wakeAdvertiser.start(address) { outcome ->
                    if (host.isForeground) host.toast(host.activity.getString(when (outcome) {
                        CameraWakeAdvertiser.Outcome.ATTEMPTED -> R.string.wake_attempted
                        CameraWakeAdvertiser.Outcome.PERMISSION -> R.string.wake_permission_required
                        CameraWakeAdvertiser.Outcome.BUSY -> R.string.wake_busy
                        CameraWakeAdvertiser.Outcome.UNAVAILABLE -> R.string.wake_unavailable
                        CameraWakeAdvertiser.Outcome.FAILED -> R.string.wake_failed
                    }))
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }
}
