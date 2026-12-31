package io.longday.openaction.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import io.longday.openaction.core.FileLog
import io.longday.openaction.rsdk.CameraWake

/** Owned by one visible Activity; Android and a local watchdog both bound radio activity. */
internal class CameraWakeAdvertiser(private val context: Context) {
    enum class Outcome { ATTEMPTED, UNAVAILABLE, BUSY, PERMISSION, FAILED }
    private val main = Handler(Looper.getMainLooper())
    private data class Active(val advertiser: BluetoothLeAdvertiser, val callback: AdvertiseCallback,
        val timeout: Runnable)
    private var active: Active? = null

    companion object {
        fun permissions(context: Context): Array<String> {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return emptyArray()
            return arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
                .filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
                .toTypedArray()
        }
    }

    @SuppressLint("MissingPermission")
    fun start(address: String, outcome: (Outcome) -> Unit) {
        fun reject(result: Outcome, reason: String) {
            log(reason)
            outcome(result)
        }
        if (active != null) return reject(Outcome.BUSY, "already advertising")
        if (permissions(context).isNotEmpty()) return reject(Outcome.PERMISSION, "missing Bluetooth permission")
        val payload = CameraWake.manufacturerPayload(address) ?: return reject(Outcome.UNAVAILABLE, "address not wakeable")
        val advertiser = try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter?.isEnabled != true) return reject(Outcome.UNAVAILABLE, "adapter off or missing")
            adapter.bluetoothLeAdvertiser
        } catch (e: SecurityException) {
            FileLog.failure("Wake: get advertiser", e)
            return outcome(Outcome.PERMISSION)
        }
        if (advertiser == null) return reject(Outcome.UNAVAILABLE, "no advertiser")
        val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTimeout(CameraWake.BROADCAST_MS).setConnectable(true).build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
            .addManufacturerData(CameraWake.MANUFACTURER_ID, payload).build()
        var started = false
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                if (active?.callback !== this) return
                started = true
            }
            override fun onStartFailure(errorCode: Int) {
                if (active?.callback !== this) return
                log("start failed: errorCode=$errorCode")
                cancel()
                outcome(Outcome.FAILED)
            }
        }
        val watchdog = Runnable {
            if (active?.callback === callback) {
                log("watchdog: started=$started")
                cancel()
                outcome(if (started) Outcome.ATTEMPTED else Outcome.FAILED)
            }
        }
        active = Active(advertiser, callback, watchdog)
        main.postDelayed(watchdog, CameraWake.BROADCAST_MS + 750L)
        try {
            advertiser.startAdvertising(settings, data, callback)
        } catch (e: SecurityException) {
            FileLog.failure("Wake: start advertising", e)
            cancel()
            outcome(Outcome.PERMISSION)
        } catch (e: IllegalStateException) {
            FileLog.failure("Wake: start advertising", e)
            cancel()
            outcome(Outcome.UNAVAILABLE)
        } catch (e: IllegalArgumentException) {
            FileLog.failure("Wake: start advertising", e)
            cancel()
            outcome(Outcome.FAILED)
        }
    }

    @SuppressLint("MissingPermission")
    fun cancel() {
        val pending = active ?: return
        active = null
        main.removeCallbacks(pending.timeout)
        runCatching { pending.advertiser.stopAdvertising(pending.callback) }
            .onFailure { FileLog.failure("Wake: stop advertising", it) }
    }

    private fun log(reason: String) {
        val line = "Wake: $reason"
        Log.i("Open Action", line)
        FileLog.write(line)
    }
}
