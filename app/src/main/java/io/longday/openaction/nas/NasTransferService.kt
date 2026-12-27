package io.longday.openaction.nas

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Binder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import io.longday.openaction.R
import io.longday.openaction.net.MediaDownloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.Inet4Address

/** Local binding keeps selection and credentials out of Android's intent history. */
internal class NasTransferService : Service() {
    interface Transfer {
        val network: Network
        val batch: NasBatch
        suspend fun submit(destination: NasDestination)
        fun published(original: NasOriginal, uri: Uri)
        fun finished(failure: Failure?)
    }

    enum class Failure { NETWORK, RECEIVER, STORAGE, CAMERA, CANCELLED }

    inner class Control : Binder() {
        fun begin(transfer: Transfer) {
            check(active == null)
            active = transfer
            try {
                startForegroundService(Intent(this@NasTransferService, NasTransferService::class.java))
            } catch (e: RuntimeException) {
                active = null
                throw e
            }
        }

        fun cancel() = stopTransfer()
    }

    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var active: Transfer? = null
    private var work: Job? = null
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }

    override fun onBind(intent: Intent) = Control()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val transfer = active
        if (transfer == null || intent?.action == STOP) {
            stopTransfer()
            return START_NOT_STICKY
        }
        if (work != null) return START_NOT_STICKY
        val title = getString(R.string.nas_receiving)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW),
        )
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setOngoing(true)
            .addAction(0, getString(R.string.cancel), stop).build()
        startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        work = scope.launch {
            var failure: Failure? = Failure.NETWORK
            try {
                withContext(Dispatchers.IO) {
                    val network = transfer.network
                    val address = wifiAddress(network) ?: return@withContext
                    val batch = transfer.batch
                    failure = Failure.STORAGE
                    if (!batch.fits(noBackupFilesDir.usableSpace)) return@withContext
                    failure = Failure.RECEIVER
                    NasReceiver.start(this@NasTransferService, address).use { receiver ->
                        fun connected(): Boolean {
                            ensureActive()
                            if (wifiAddress(network) != address) {
                                failure = Failure.NETWORK
                                return false
                            }
                            if (!receiver.running) {
                                failure = Failure.RECEIVER
                                return false
                            }
                            return true
                        }
                        if (!connected()) return@withContext
                        failure = Failure.CAMERA
                        withContext(Dispatchers.Main) { withTimeout(60_000) { transfer.submit(receiver.destination) } }
                        while (!batch.complete) {
                            if (!connected()) return@withContext
                            failure = Failure.STORAGE
                            val now = SystemClock.elapsedRealtime()
                            batch.collect(receiver.inbox.toPath(), now) { original, source ->
                                val uri = MediaDownloader.publishReceived(
                                    this@NasTransferService, original.file, source, original.bytes,
                                ) { ensureActive() }
                                transfer.published(original, uri)
                            }
                            if (batch.stalled(now)) {
                                failure = Failure.CAMERA
                                return@withContext
                            }
                            if (!batch.complete) delay(1000)
                        }
                    }
                    failure = null
                }
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                failure = Failure.CAMERA
            } catch (_: CancellationException) {
                failure = Failure.CANCELLED
            } catch (_: IOException) {
                // Preserve the active stage; raw errors can include private paths.
            } catch (_: SecurityException) {
                // Permission was revoked while using the network or media collection.
            } finally {
                work = null
                finish(transfer, failure)
            }
        }
        return START_NOT_STICKY
    }

    private fun wifiAddress(network: Network): Inet4Address? {
        if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return null
        return connectivity.getLinkProperties(network)?.linkAddresses?.firstNotNullOfOrNull {
            (it.address as? Inet4Address)?.takeIf { ip -> ip.isSiteLocalAddress }
        }
    }

    private fun stopTransfer() {
        val job = work
        if (job != null) job.cancel() else finish(active, Failure.CANCELLED)
    }

    private fun finish(transfer: Transfer?, failure: Failure?) {
        active = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        transfer?.finished(failure)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "nas_delivery"
        const val ID = 43
        const val STOP = "io.longday.openaction.STOP_NAS"
    }
}
