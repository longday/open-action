package io.longday.openaction.nas

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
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
import io.longday.openaction.core.FileLog
import io.longday.openaction.net.MediaDownloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.Inet4Address

/** Never submit a job when binding the new receiver fails or its process already exited. */
internal inline fun withNasReceiver(
    start: () -> NasReceiver,
    submit: (NasReceiver) -> Boolean,
    collect: (NasReceiver) -> NasTransferService.Failure?,
): NasTransferService.Failure? {
    val receiver = try {
        start()
    } catch (_: IOException) {
        return NasTransferService.Failure.RECEIVER
    }
    return receiver.use { if (submit(it)) collect(it) else NasTransferService.Failure.RECEIVER }
}

/** Local binding keeps selection and credentials out of Android's intent history. */
internal class NasTransferService : Service() {
    class Transfer(
        val batch: NasBatch,
        val camera: BluetoothDevice,
        val delivery: NasDelivery,
        val selectNetwork: suspend (List<NasWifiScan.Network>) -> NasSelection?,
        /** The camera is set up and nothing has been sent. False ends the session without a job. */
        val confirmSend: suspend () -> Boolean,
        val finished: (Uri?, Failure?) -> Unit,
    ) {
        var published: Uri? = null
    }

    enum class Failure { NETWORK, RECEIVER, STORAGE, CAMERA, SCAN, JOIN, EXPIRED, CANCELLED }

    inner class Control : Binder() {
        fun begin(transfer: Transfer, releaseCamera: Runnable) {
            check(active == null)
            cameraNetwork = connectivity.boundNetworkForProcess
            release = releaseCamera
            active = transfer
            try {
                startForegroundService(Intent(this@NasTransferService, NasTransferService::class.java))
                running = this@NasTransferService
            } catch (e: RuntimeException) {
                active = null
                release = null
                cameraNetwork = null
                throw e
            }
        }

        fun cancel() = stopTransfer()
    }

    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var active: Transfer? = null
    private var release: Runnable? = null
    private var cameraNetwork: Network? = null
    private var cancelPending = false
    private var afterShutdown: (() -> Unit)? = null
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
        if (cancelPending) {
            finish(transfer, Failure.CANCELLED)
            return START_NOT_STICKY
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var failure: Failure? = Failure.NETWORK
            try {
                checkNotNull(release).run()
                release = null
                if (connectivity.boundNetworkForProcess != null) return@launch
                connectivity.withNasLan(cameraNetwork) { network, address ->
                    failure = Failure.CAMERA
                    val lan = NasCameraLan(connect = { lost -> NasGatt.open(this@NasTransferService, transfer.camera, lost) })
                    failure = lan.use(transfer.selectNetwork) { submission ->
                        withContext(Dispatchers.IO) { receive(transfer, network, address, submission) }
                    }
                }
            } catch (_: NasLinkLost) {
                failure = Failure.CAMERA
            } catch (_: LanLost) {
                failure = Failure.NETWORK
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                failure = Failure.CAMERA
            } catch (_: CancellationException) {
                failure = Failure.CANCELLED
            } catch (e: NasWifiFailure) {
                failure = e.failure
                // Fixed step names only: no network name, address or credentials.
                FileLog.warning("Camera delivery stopped: ${e.step}${e.code?.let { " (code $it)" }.orEmpty()}")
            } catch (_: IOException) {
                // Preserve the active stage; raw errors can include private paths.
            } catch (_: SecurityException) {
                // Permission was revoked while using the network or media collection.
            } finally {
                work = null
                finish(transfer, failure)
            }
        }
        work = job
        job.start()
        return START_NOT_STICKY
    }

    private suspend fun receive(
        transfer: Transfer, network: Network, address: Inet4Address, submission: NasSubmission,
    ): Failure? {
        fun current() = connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
            connectivity.getLinkProperties(network)?.localAddress() == address

        val context = currentCoroutineContext()
        val batch = transfer.batch
        val selection = batch.remaining.singleOrNull() ?: return Failure.CAMERA
        if (!current()) return Failure.NETWORK
        try {
            NasReceiver.clearAbandoned(this)
        } catch (_: IOException) {
            return Failure.STORAGE
        }
        if (!batch.fits(noBackupFilesDir.usableSpace)) return Failure.STORAGE
        batch.beginAttempt()
        return withNasReceiver(
            start = { NasReceiver.start(this, address) },
            submit = { receiver ->
                withContext(Dispatchers.Main) {
                    if (!current()) throw LanLost()
                    if (!receiver.running) false else {
                        submission.submit(receiver.destination, selection) {
                            val send = withTimeoutOrNull(OWNER_STEP_MS) { transfer.confirmSend() }
                                ?: throw NasWifiFailure("confirmation timeout", failure = Failure.EXPIRED)
                            if (!send) throw CancellationException("Delivery declined")
                            if (!current()) throw LanLost()
                            if (!receiver.running) throw NasWifiFailure("receiver stopped", failure = Failure.RECEIVER)
                            // Setup must not transfer anything by itself.
                            if (receiver.inbox.walk().any { it.isFile }) throw NasWifiFailure("file before confirmation")
                        }
                        transfer.delivery.receiving()
                        true
                    }
                }
            },
        ) { receiver ->
            while (!batch.complete) {
                context.ensureActive()
                if (!current()) return Failure.NETWORK
                if (!receiver.running) return Failure.RECEIVER
                val now = SystemClock.elapsedRealtime()
                try {
                    batch.collect(receiver.inbox.toPath(), now) { original, source ->
                        val uri = MediaDownloader.publishReceived(this, transfer.camera.address, original.file, source, original.bytes) {
                            context.ensureActive()
                        }
                        transfer.published = uri
                    }
                } catch (_: IOException) {
                    return Failure.STORAGE
                } catch (_: SecurityException) {
                    return Failure.STORAGE
                }
                if (batch.stalled(now)) return Failure.CAMERA
                if (!batch.complete) delay(1000)
            }
            null
        }
    }

    private fun stopTransfer() {
        // An accepted foreground start must post its notification even if cancelled before dispatch.
        when {
            work != null -> work?.cancel()
            active != null -> cancelPending = true
            else -> stopSelf()
        }
    }

    private fun finish(transfer: Transfer?, failure: Failure?) {
        active = null
        release = null
        cameraNetwork = null
        cancelPending = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        running = null
        val exit = afterShutdown
        afterShutdown = null
        if (transfer != null) {
            transfer.delivery.finished(transfer.published != null)
            transfer.finished(transfer.published, failure)
        }
        exit?.invoke()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "nas_delivery"
        private const val ID = 43
        private const val STOP = "io.longday.openaction.STOP_NAS"

        // Main thread only. A bound service can outlive its Activity during a transfer.
        private var running: NasTransferService? = null

        /** The transfer owns the camera's only BLE link, also when its screen is gone. */
        val transferring get() = running != null

        fun shutdown(done: () -> Unit) {
            val service = running ?: return done()
            service.afterShutdown = done
            service.stopTransfer()
        }
    }
}
