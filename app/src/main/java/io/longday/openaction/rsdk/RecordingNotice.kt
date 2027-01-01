package io.longday.openaction.rsdk

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.core.app.NotificationCompat
import io.longday.openaction.R

internal data class NoticeSettings(val enabled: Boolean = false, val intervalSeconds: Int = 60) {
    val intervalMs get() = intervalSeconds * 1_000L

    companion object {
        fun parse(enabled: Boolean, interval: String): NoticeSettings? =
            interval.toIntOrNull()?.takeIf { it > 0 }?.let { NoticeSettings(enabled, it) }
    }
}

/** When to show the next notification. A late report neither ends the recording nor repeats a notification early. */
internal class NoticeSchedule {
    private var last: Long? = null

    /** Returns false once the recording is over. */
    fun update(now: Long, report: Long?, settings: NoticeSettings, show: () -> Unit): Boolean {
        if (!settings.enabled || report == null) {
            last = null
            return false
        }
        val fresh = now - report in 0L..CameraLinks.NUMERIC_FRESH_MS
        if (fresh && last.let { it == null || now - it >= settings.intervalMs }) {
            last = now
            show()
        }
        return true
    }
}

/**
 * Notifications on their own channel while the camera records, for apps that pass them on to a watch. Each one is new,
 * because such apps often skip updates of a shown one, and replaces the previous one.
 */
internal class RecordingNotices(
    private val context: Context, private val name: (CameraLinks.Key) -> String?, private val log: (String) -> Unit,
) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val schedule = NoticeSchedule()
    private var shown = 0

    init { createChannel(context) }

    /** Runs with every camera report. */
    fun refresh(recording: CameraLinks.Link<*>?, settings: NoticeSettings) {
        val active = schedule.update(SystemClock.elapsedRealtime(), recording?.numericAtMs, settings) {
            show(recording!!, settings)
        }
        if (!active) end()
    }

    private fun show(link: CameraLinks.Link<*>, settings: NoticeSettings) {
        if (shown == 0) log("Recording notifications: started, every ${settings.intervalSeconds} s, allowed=" +
            (manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE))
        val time = DateUtils.formatElapsedTime(link.numeric?.recordTimeS?.toLong() ?: 0L)
        manager.notify(TAG, ++shown, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_recording)
            .setContentTitle(context.getString(R.string.notice_recording))
            .setContentText(listOfNotNull(name(link.key), time).joinToString(" · "))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setGroup(TAG)
            // In case the phone ends the app during the recording.
            .setTimeoutAfter(settings.intervalMs + TIMEOUT_MARGIN_MS)
            .build())
        manager.cancel(TAG, shown - 1)
    }

    fun end() {
        if (shown == 0) return
        manager.cancel(TAG, shown)
        log("Recording notifications: ended after $shown")
        shown = 0
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val TAG = "recording"
        private const val TIMEOUT_MARGIN_MS = 15_000L

        /** Silent, because the camera would record the sound. The owner can change that in the phone's settings. */
        fun createChannel(context: Context) = context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.notices_title), NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
            })
    }
}
