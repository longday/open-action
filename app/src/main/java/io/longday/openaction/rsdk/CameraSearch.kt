package io.longday.openaction.rsdk

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import io.longday.openaction.ble.OsmoScanner
import io.longday.openaction.ble.WaitingLink
import io.longday.openaction.core.ErrorReports
import io.longday.openaction.core.ReportEvent
import io.longday.openaction.core.ReportField
import io.longday.openaction.core.describeFailure

/** When to look for a camera without a screen. Uses elapsed time, which includes deep sleep. */
internal class SearchPace(private val startedAt: Long) {
    private val nextProbe = mutableMapOf<String, Long>()

    fun quick(now: Long) = now - startedAt < QUICK_MS

    /**
     * Calls [start] when it is time to check [address]. At first only [CameraProbe] limits the pace, to notice the
     * power button at once. A check that did not start, because another camera is being checked, costs no pause.
     */
    fun probe(address: String, now: Long, start: () -> Boolean): Boolean {
        if (!quick(now) && now < (nextProbe[address] ?: 0L)) return false
        if (!start()) return false
        nextProbe[address] = now + SLOW_MS
        return true
    }

    /** From the end of a check to the next waiting link. */
    fun pause(now: Long) = if (quick(now)) LINGER_MS else SLOW_MS

    companion object {
        /** Android keeps a closed link for 4 more seconds, and a new one would hold on to it. */
        const val LINGER_MS = 6_000L
        const val QUICK_MS = 3 * 60 * 60_000L
        /** From the start of one check to the next. */
        const val SLOW_MS = 20_000L
    }
}

/** Looks for a switched-on camera while the app is not on screen. Main thread only. */
internal class CameraSearch(
    private val context: Context, private val addresses: Set<String>, private val log: (String) -> Unit,
    private val busy: () -> Boolean, private val found: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val pace = SearchPace(SystemClock.elapsedRealtime())
    // The answer deadline of a check does not run while the phone sleeps.
    private val power = context.getSystemService(PowerManager::class.java)
    private val awake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenAction:search").apply { setReferenceCounted(false) }
    private var scanner: OsmoScanner? = null
    private var sightings = 0
    private var firstAt = 0L
    private var scannedAt = 0L
    private var awakeUntil = 0L
    private var links = 0
    private val arrivals = addresses.map(::Arrival)

    private inner class Arrival(val address: String) : Runnable {
        private var link: WaitingLink? = null

        override fun run() {
            close()
            val adapter = adapter() ?: return
            lateinit var current: WaitingLink
            // The phone may fall asleep again before the main thread gets the event.
            runCatching {
                current = WaitingLink(context, adapter.getRemoteDevice(address)) { linked ->
                    awake.acquire(CHECK_MS)
                    main.post { if (link === current) changed(linked) }
                }
                link = current
            }.onFailure { log(describeFailure("Remote: wait for the camera", it)) }
        }

        private fun changed(linked: Boolean) {
            if (linked) links++
            if (!linked || !check(address)) pause()
        }

        fun pause() {
            close()
            val pause = pace.pause(SystemClock.elapsedRealtime())
            stayAwake(pause + 1_000L)
            main.postDelayed(this, pause)
        }

        fun close() {
            main.removeCallbacks(this)
            link?.close()
            link = null
        }
    }

    // Android slows down or drops a scan that runs for long, and Bluetooth may have been off meanwhile.
    private val renew = object : Runnable {
        override fun run() {
            scan()
            arrivals.forEach { it.run() }
            main.postDelayed(this, RENEW_MS)
        }
    }

    // A pending renewal does not run while the phone sleeps.
    private val bluetooth = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON) {
                scan()
                arrivals.forEach { it.run() }
            }
        }
    }

    fun start() {
        ErrorReports.note(ReportEvent.SEARCH_STARTED,
            ReportField.BATTERY_UNRESTRICTED of power.isIgnoringBatteryOptimizations(context.packageName))
        log("Remote: looking for the camera in the background, battery unrestricted=" +
            power.isIgnoringBatteryOptimizations(context.packageName))
        ContextCompat.registerReceiver(context, bluetooth, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED)
        renew.run()
    }

    fun stop() {
        main.removeCallbacks(renew)
        context.unregisterReceiver(bluetooth)
        scanner?.stop()
        scanner = null
        arrivals.forEach { it.close() }
        logSightings()
        CameraProbe.cancel()
    }

    private fun logSightings() {
        if (scannedAt == 0L) return
        log("Remote: background ${summary()}")
        scannedAt = 0L
        links = 0
    }

    fun summary() = if (scannedAt == 0L) "no scan, Bluetooth is off" else
        "scan for ${(SystemClock.elapsedRealtime() - scannedAt) / 1000} s: " +
            (if (sightings == 0) "no camera in range" else "camera seen $sightings times, first after ${firstAt - scannedAt} ms") +
            "; links opened without it: $links, screen on=${power.isInteractive}, idle=${power.isDeviceIdleMode}"

    private fun adapter() = context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }

    private fun stayAwake(ms: Long) {
        val until = SystemClock.elapsedRealtime() + ms
        if (awake.isHeld && until <= awakeUntil) return
        awakeUntil = until
        awake.acquire(ms)
    }

    private fun scan() {
        scanner?.stop()
        scanner = null
        logSightings()
        val adapter = adapter() ?: return
        lateinit var current: OsmoScanner
        current = OsmoScanner(adapter, object : OsmoScanner.Listener {
            override fun onLog(s: String) = Unit
            override fun onFailed(code: Int) = log("Remote: background scan failed ($code)")
            override fun onHit(device: BluetoothDevice, rssi: Int, name: String?, modelGuess: String?, modelId: Int?) {
                if (scanner === current) seen(device.address)
            }
        }, watchAddresses = addresses, backgroundMode =
            if (pace.quick(SystemClock.elapsedRealtime())) ScanSettings.SCAN_MODE_BALANCED else ScanSettings.SCAN_MODE_LOW_POWER)
        scanner = current
        sightings = 0
        scannedAt = SystemClock.elapsedRealtime()
        current.start()
    }

    private fun seen(address: String) {
        if (sightings++ == 0) firstAt = SystemClock.elapsedRealtime()
        val wasHeld = awake.isHeld
        if (!check(address) && !wasHeld && awake.isHeld) awake.release()
    }

    private fun check(address: String): Boolean {
        if (busy()) return false
        stayAwake(CHECK_MS)
        return pace.probe(address, SystemClock.elapsedRealtime()) {
            CameraProbe.start(context, address, log, silent = {
                if (awake.isHeld) awake.release()
                arrivals.first { it.address == address }.pause()
            }) {
                stayAwake(CONNECT_MS)
                ErrorReports.note(ReportEvent.CAMERA_FOUND)
                found(address)
            }
        }
    }

    private companion object {
        const val RENEW_MS = 5 * 60_000L
        /** Opening the link takes up to 12 seconds, the answer up to 5. */
        const val CHECK_MS = 18_000L
        const val CONNECT_MS = 40_000L
    }
}
