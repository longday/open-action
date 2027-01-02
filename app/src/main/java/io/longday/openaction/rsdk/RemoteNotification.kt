package io.longday.openaction.rsdk

import android.app.ActivityManager
import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import android.widget.RemoteViews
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

/** With [timerS] the phone runs a timer from that many seconds by itself. */
internal fun GpsService.remoteNotification(title: String, text: String, open: PendingIntent, searching: Boolean, repeated: Boolean,
    timerS: Int?): Notification {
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
        // A watch signalled every update of a plain notification with the same title, but not of one with a layout of its own.
        .setShowWhen(repeated)
        .apply {
            if (timerS == null) return@apply
            val view = RemoteViews(packageName, R.layout.notification_recording).apply {
                setTextViewText(R.id.notification_state, title)
                setTextViewText(R.id.notification_details, text)
                setChronometer(R.id.notification_timer, SystemClock.elapsedRealtime() - timerS * 1_000L, null, true)
            }
            setStyle(NotificationCompat.DecoratedCustomViewStyle())
            setCustomContentView(view)
            setCustomBigContentView(view)
        }
        .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(if (searching) R.string.gps_notif_search_stop else R.string.dashboard_disconnect_all), stop)
        .build()
}
