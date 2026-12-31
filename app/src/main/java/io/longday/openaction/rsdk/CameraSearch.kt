package io.longday.openaction.rsdk

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import io.longday.openaction.ble.OsmoScanner

/** When to look for a camera without a screen. Uses elapsed time, which includes deep sleep. */
internal class SearchPace(private val startedAt: Long) {
    private val nextProbe = mutableMapOf<String, Long>()

    fun expired(now: Long) = now - startedAt >= LIMIT_MS

    /** Whether to check [address] now. A switched-off camera advertises all the time, and every check costs it charge. */
    fun probe(address: String, now: Long): Boolean {
        if (now < (nextProbe[address] ?: 0L)) return false
        nextProbe[address] = now + if (now - startedAt < QUICK_MS) QUICK_PAUSE_MS else PAUSE_MS
        return true
    }

    companion object {
        const val LIMIT_MS = 12 * 60 * 60_000L
        const val QUICK_MS = 30 * 60_000L
        const val QUICK_PAUSE_MS = 20_000L
        const val PAUSE_MS = 60_000L
    }
}

/** Looks for a switched-on camera while the app is not on screen. Main thread only. */
internal class CameraSearch(
    private val context: Context, private val addresses: Set<String>, private val log: (String) -> Unit,
    private val busy: () -> Boolean, private val found: (String) -> Unit, private val expired: () -> Unit,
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
            if (pace.expired(SystemClock.elapsedRealtime())) return expired()
            scan()
            main.postDelayed(this, RENEW_MS)
        }
    }

    fun start() {
        log("Remote: looking for the camera in the background")
        renew.run()
    }

    fun stop() {
        main.removeCallbacks(renew)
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
        }, watchAddresses = addresses, background = true)
        scanner = current
        current.start()
    }

    private fun seen(address: String) {
        val now = SystemClock.elapsedRealtime()
        if (pace.expired(now)) return expired()
        if (busy() || !pace.probe(address, now)) return
        awake.acquire(AWAKE_MS)
        CameraProbe.start(context, address, log) { found(address) }
    }

    private companion object {
        const val RENEW_MS = 5 * 60_000L
        /** A check and, when the camera answers, connecting to it. */
        const val AWAKE_MS = 30_000L
    }
}
