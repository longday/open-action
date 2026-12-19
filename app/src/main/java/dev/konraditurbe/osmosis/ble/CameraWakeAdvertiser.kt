package dev.konraditurbe.osmosis.ble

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
import androidx.core.content.ContextCompat
import dev.konraditurbe.osmosis.rsdk.CameraWake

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
        if (active != null) return outcome(Outcome.BUSY)
        if (permissions(context).isNotEmpty()) return outcome(Outcome.PERMISSION)
        val payload = CameraWake.manufacturerPayload(address) ?: return outcome(Outcome.UNAVAILABLE)
        val advertiser = try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter?.isEnabled == true) adapter.bluetoothLeAdvertiser else null
        } catch (_: SecurityException) { return outcome(Outcome.PERMISSION) }
        if (advertiser == null) return outcome(Outcome.UNAVAILABLE)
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
                cancel()
                outcome(Outcome.FAILED)
            }
        }
        val watchdog = Runnable {
            if (active?.callback === callback) {
                cancel()
                outcome(if (started) Outcome.ATTEMPTED else Outcome.FAILED)
            }
        }
        active = Active(advertiser, callback, watchdog)
        main.postDelayed(watchdog, CameraWake.BROADCAST_MS + 750L)
        try {
            advertiser.startAdvertising(settings, data, callback)
        } catch (_: SecurityException) {
            cancel()
            outcome(Outcome.PERMISSION)
        } catch (_: IllegalStateException) {
            cancel()
            outcome(Outcome.UNAVAILABLE)
        } catch (_: IllegalArgumentException) {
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
    }
}
