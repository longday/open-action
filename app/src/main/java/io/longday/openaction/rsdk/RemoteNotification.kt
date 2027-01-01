package io.longday.openaction.rsdk

import android.app.ActivityManager
import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.longday.openaction.R
import io.longday.openaction.ui.MainActivity

internal fun GpsService.openApp(): PendingIntent {
    // Match the task's original filter (launcher or camera shortcut) without replaying extras.
    // A mismatched MAIN intent can stack a second MainActivity above the video editor.
    val mainActivity = ComponentName(this, MainActivity::class.java)
    val task = getSystemService(ActivityManager::class.java).appTasks
        .firstNotNullOfOrNull { it.taskInfo.baseIntent.takeIf { base -> base.component == mainActivity } }
    return PendingIntent.getActivity(
        this, 1,
        (task?.cloneFilter() ?: Intent.makeMainActivity(mainActivity))
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
        PendingIntent.FLAG_IMMUTABLE,
    )
}

/** With [recordedSeconds] the phone runs a timer by itself. */
internal fun GpsService.remoteNotification(title: String, text: String, open: PendingIntent, searching: Boolean, recordedSeconds: Int?): Notification {
    val stop = PendingIntent.getService(
        this, 0, Intent(this, GpsService::class.java).setAction(GpsService.ACTION_STOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    return NotificationCompat.Builder(this, GpsService.CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
        .setContentTitle(title)
        .setContentText(text)
        .setContentIntent(open)
        .setOngoing(true)
        .setShowWhen(recordedSeconds != null)
        .setUsesChronometer(recordedSeconds != null)
        .setWhen(System.currentTimeMillis() - (recordedSeconds ?: 0) * 1_000L)
        .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(if (searching) R.string.gps_notif_search_stop else R.string.dashboard_disconnect_all), stop)
        .build()
}
