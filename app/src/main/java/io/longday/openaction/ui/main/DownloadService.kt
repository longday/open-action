package io.longday.openaction.ui.main

import android.app.ActivityManager
import android.app.Notification
import android.content.ComponentName
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import io.longday.openaction.R
import io.longday.openaction.downloadPrefs
import io.longday.openaction.ui.MainActivity
import io.longday.openaction.ui.main.TransferControl.Action

/** Main-thread ownership. Only a visible Files action can create work; stale intents cannot. */
internal class DownloadService : Service() {
    private var lastUpdate = 0L
    private val open by lazy {
        val main = ComponentName(this, MainActivity::class.java)
        val task = getSystemService(ActivityManager::class.java).appTasks
            .firstNotNullOfOrNull { it.taskInfo.baseIntent.takeIf { base -> base.component == main } }
        PendingIntent.getActivity(this, ID, (task?.cloneFilter() ?: Intent.makeMainActivity(main))
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
            PendingIntent.FLAG_IMMUTABLE)
    }
    private val manager get() = getSystemService(NotificationManager::class.java)
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val worker = active
        if (worker == null || worker.foregroundOnly) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (intent?.getStringExtra(RUN) != worker.control.id) return START_NOT_STICKY
        if (!worker.started) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.transfer_channel),
                NotificationManager.IMPORTANCE_LOW))
            try {
                startForeground(ID, notification(worker), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } catch (_: SecurityException) {
                worker.reject()
                stopSelfResult(startId)
                return START_NOT_STICKY
            } catch (_: IllegalStateException) {
                worker.reject()
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            service = this
            worker.start()
        }
        Action.entries.firstOrNull { it.name == intent.action }?.let { worker.action(worker.control.id, it) }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        if (service !== this) return
        active?.stopForRecovery()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (service === this) {
            service = null
            active?.stopForRecovery()
        }
        super.onDestroy()
    }

    private fun notification(worker: DownloadWorker): Notification {
        val paused = worker.control.paused
        fun command(action: Action): PendingIntent {
            val intent = Intent(this, DownloadService::class.java).setAction(action.name)
                .putExtra(RUN, worker.control.id).setData(Uri.fromParts("transfer", worker.control.id, null))
            return PendingIntent.getService(this, ID, intent, PendingIntent.FLAG_IMMUTABLE)
        }
        val count = worker.run.jobs.size
        val title = getString(if (paused) R.string.transfer_paused else R.string.transfer_channel)
        val text = if (worker.total > 0) getString(R.string.file_progress, worker.percent,
            fmtBytes(this, worker.bytes), fmtBytes(this, worker.total)) else fmtBytes(this, worker.bytes)
        val public = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title).setOngoing(true).build()
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_download)
            .setContentTitle(if (worker.index == 0) title else "$title · ${worker.index}/$count")
            .setContentText(if (worker.name.isEmpty()) getString(R.string.download_running) else getString(R.string.transfer_file, worker.name, text))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setProgress(100, worker.percent, worker.total <= 0)
            .addAction(0, getString(if (paused) R.string.transfer_resume else R.string.transfer_pause),
                command(if (paused) Action.RESUME else Action.PAUSE))
            .addAction(0, getString(R.string.cancel), command(Action.CANCEL)).build()
    }

    companion object {
        private const val RUN = "run"
        private const val CHANNEL = "camera_downloads"
        private const val ID = 47
        private const val DELIVERY = "pending_preparation"
        private var service: DownloadService? = null
        var active: DownloadWorker? = null
            private set

        fun launch(worker: DownloadWorker) {
            check(active == null)
            active = worker
            if (worker.foregroundOnly) return worker.start()
            val intent = Intent(worker.context, DownloadService::class.java).putExtra(RUN, worker.control.id)
            try {
                worker.context.startForegroundService(intent)
            } catch (_: IllegalStateException) {
                worker.reject()
            } catch (_: SecurityException) {
                worker.reject()
            }
        }

        fun notificationsEnabled(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }

        fun update(worker: DownloadWorker, force: Boolean) {
            val owner = service ?: return
            if (active !== worker || worker.control.cancelled) return
            val now = SystemClock.elapsedRealtime()
            if (!force && now - owner.lastUpdate < 750) return
            owner.lastUpdate = now
            if (notificationsEnabled(owner)) owner.manager.notify(ID, owner.notification(worker))
        }

        fun retire(worker: DownloadWorker) {
            if (active !== worker) return
            active = null
            val owner = service ?: return
            service = null
            owner.stopForeground(STOP_FOREGROUND_REMOVE)
            owner.stopSelf()
        }

        fun deliver(context: Context, originals: List<Uri>?) {
            if (!originals.isNullOrEmpty()) context.downloadPrefs.edit {
                putString(DELIVERY, originals.joinToString("\n"))
            }
        }

        fun takeDelivery(context: Context): ArrayList<Uri>? {
            val value = context.downloadPrefs.getString(DELIVERY, null) ?: return null
            context.downloadPrefs.edit { remove(DELIVERY) }
            return value.lineSequence().mapTo(ArrayList()) { it.toUri() }
        }
    }
}
