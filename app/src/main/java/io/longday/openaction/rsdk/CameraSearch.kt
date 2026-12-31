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

    companion object {
        const val QUICK_MS = 3 * 60 * 60_000L
        /** From one check to the next: up to 5 seconds of waiting for an answer and a pause of 15. */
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
    private val awake = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenAction:search").apply { setReferenceCounted(false) }
    private var scanner: OsmoScanner? = null

    // Android slows down or drops a scan that runs for long, and Bluetooth may have been off meanwhile.
    private val renew = object : Runnable {
        override fun run() {
            scan()
            main.postDelayed(this, RENEW_MS)
        }
    }

    // A pending renewal does not run while the phone sleeps.
    private val bluetooth = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON) scan()
        }
    }

    fun start() {
        log("Remote: looking for the camera in the background")
        ContextCompat.registerReceiver(context, bluetooth, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED)
        renew.run()
    }

    fun stop() {
        main.removeCallbacks(renew)
        context.unregisterReceiver(bluetooth)
        scanner?.stop()
        scanner = null
        CameraProbe.cancel()
    }

    private fun scan() {
        scanner?.stop()
        scanner = null
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled } ?: return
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
        current.start()
    }

    private fun seen(address: String) {
        if (busy()) return
        val started = pace.probe(address, SystemClock.elapsedRealtime()) {
            CameraProbe.start(context, address, log) {
                awake.acquire(CONNECT_MS)
                found(address)
            }
        }
        if (started) awake.acquire(CHECK_MS)
    }

    private companion object {
        const val RENEW_MS = 5 * 60_000L
        const val CHECK_MS = 6_000L
        const val CONNECT_MS = 20_000L
    }
}
