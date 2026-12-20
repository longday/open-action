package dev.konraditurbe.osmosis.ui.main

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.content.Intent
import android.location.LocationManager
import androidx.core.net.toUri
import android.provider.Settings
import androidx.core.location.LocationManagerCompat
import dev.konraditurbe.osmosis.core.ScanAction
import dev.konraditurbe.osmosis.core.ScanBlock
import dev.konraditurbe.osmosis.core.ScanDiagnosis
import dev.konraditurbe.osmosis.core.ScanStatus
import dev.konraditurbe.osmosis.core.ScanPhase
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.ble.Brand
import dev.konraditurbe.osmosis.ble.CameraModel
import dev.konraditurbe.osmosis.ble.OsmoScanner
import dev.konraditurbe.osmosis.ui.CamRow

internal data class ScannedCamera(val device: BluetoothDevice, val name: String?, val brand: Brand, val rssi: Int, val modelId: Int?, val model: CameraModel)

internal interface ScanResults {
    val isScanning: Boolean
    val status: ScanStatus?
    val scanPhase: ScanPhase
    fun recover(action: ScanAction)
    fun lookup(mac: String): ScannedCamera?
    fun all(): List<ScannedCamera>
    fun modelIdFor(mac: String): Int?
}

internal class ScanCoordinator(private val host: MainHost) : ScanResults {
    private var btAdapter: BluetoothAdapter? = null
    private var scanner: OsmoScanner? = null
    // The scan the user asked for, held while we send them to enable Bluetooth; resumed when they return.
    private var pendingScan: Pair<Boolean, String?>? = null
    private val enableBtLauncher = host.activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val request = pendingScan
        pendingScan = null
        if (btAdapter?.isEnabled == true) request?.let { (sel, pk) -> start(sel, pk) }
        else {
            logLine("Bluetooth still off — tap Rescan once it's on.")
            blocked(ScanBlock.BLUETOOTH_OFF)
        }
    }
    private val discovered = LinkedHashMap<String, ScannedCamera>()
    private var autoPick: String? = null
    // MAC of a camera launched from a launcher App Shortcut: connect the moment it advertises, no tap
    // (see CameraShortcuts / onHit). Cleared once consumed.
    private var autoPickMac: String? = null

    class Events(
        val onScanStarting: () -> Unit,
        val onCamerasChanged: () -> Unit,
        val onAutoPick: (BluetoothDevice) -> Unit,
        val onShortcutCameraSeen: (String) -> Unit,
    )

    val hasPendingScan get() = pendingScan != null
    override val isScanning get() = scanner != null
    override var scanPhase = ScanPhase.NOT_STARTED
        private set
    override fun lookup(mac: String) = discovered[mac]
    override fun all() = discovered.values.toList()
    override fun modelIdFor(mac: String) = discovered[mac]?.modelId

    private lateinit var connecting: () -> Boolean
    private lateinit var events: Events

    fun bind(
        connecting: () -> Boolean,
        events: Events,
    ) {
        this.connecting = connecting
        this.events = events
        btAdapter = (host.activity.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    }

    fun armShortcut(mac: String) { autoPickMac = mac }
    private var scanEnd: Runnable? = null
    private var settingsScan = false
    private var lastFailure: Int? = null
    override var status: ScanStatus? = null
        private set

    private fun stopScan() {
        scanEnd?.let(host.main::removeCallbacks)
        scanEnd = null
        scanner?.stop()
        scanner = null
    }

    fun onDestroy() = stopScan()

    private fun blocked(reason: ScanBlock) {
        status = ScanStatus.Blocked(reason)
        events.onCamerasChanged()
    }

    fun updateStatus(savedRows: List<CamRow>, newRows: List<CamRow>) {
        if (isScanning) status = ScanStatus.Scanning(discovered.size)
        else if (status is ScanStatus.Scanning || status is ScanStatus.Result || status is ScanStatus.Empty) {
            status = ScanDiagnosis.finish(discovered.size, savedRows.count { it.inRange }, savedRows.size, newRows.size, lastFailure)
        }
    }

    override fun recover(action: ScanAction) {
        when (action) {
            ScanAction.APP_SETTINGS, ScanAction.LOCATION_SETTINGS -> {
                val intent = if (action == ScanAction.APP_SETTINGS) {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${host.activity.packageName}".toUri())
                } else Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                settingsScan = true
                host.activity.startActivity(intent)
            }
            else -> start(select = true)
        }
    }

    fun onResume() {
        if (!settingsScan) return
        settingsScan = false
        start(select = true, returning = true)
    }

    fun start(select: Boolean, pick: String? = null, returning: Boolean = false) {
        if (isScanning) {
            stopScan()
            status = null
            scanPhase = ScanPhase.NOT_STARTED
            events.onCamerasChanged()
        }
        val adapter = btAdapter ?: run {
            logLine("No Bluetooth adapter.")
            blocked(ScanBlock.NO_SCANNER)
            return
        }
        val missing = requiredPerms().filter {
            ContextCompat.checkSelfPermission(host.activity, it) != PackageManager.PERMISSION_GRANTED
        }
        val locationRequired = Build.VERSION.SDK_INT < 31
        val block = ScanDiagnosis.preflight(
            granted = missing.isEmpty(),
            permanentlyDenied = returning && missing.any { !ActivityCompat.shouldShowRequestPermissionRationale(host.activity, it) },
            bluetoothEnabled = missing.isEmpty() && adapter.isEnabled,
            locationRequired = locationRequired,
            locationEnabled = !locationRequired || LocationManagerCompat.isLocationEnabled(host.activity.getSystemService(LocationManager::class.java)),
        )
        if (block != null) {
            if (returning) blocked(block)
            else when (block) {
                ScanBlock.PERMISSION -> ActivityCompat.requestPermissions(host.activity, missing.toTypedArray(), MainRequestCodes.REQ_PERMS)
                ScanBlock.BLUETOOTH_OFF -> promptEnableBluetooth(select, pick)
                else -> blocked(block)
            }
            return
        }
        autoPick = pick
        discovered.clear()
        lastFailure = null
        lateinit var current: OsmoScanner
        current = OsmoScanner(adapter, object : OsmoScanner.Listener {
            override fun onLog(s: String) = logLine(s)
            override fun onFailed(code: Int) {
                host.main.post { finishScan(current, code) }
            }
            override fun onHit(device: BluetoothDevice, rssi: Int, name: String?, modelGuess: String?, modelId: Int?) {
                if (scanner === current) recordHit(device, rssi, name, modelId)
            }
        })
        scanner = current
        scanPhase = ScanPhase.RUNNING
        status = ScanStatus.Scanning(0)
        events.onScanStarting()
        events.onCamerasChanged()
        scanEnd = Runnable { finishScan(current, null) }.also { host.main.postDelayed(it, OsmoScanner.SCAN_WINDOW_MS) }
        current.start()
    }

    private fun finishScan(current: OsmoScanner, failureCode: Int?) {
        if (current !== scanner) return
        stopScan()
        lastFailure = failureCode
        scanPhase = if (failureCode == null) ScanPhase.COMPLETED else ScanPhase.NOT_STARTED
        if (connecting()) {
            status = null
            events.onCamerasChanged()
            return
        }
        events.onCamerasChanged()
        autoPick?.let { pk ->
            discovered.values.firstOrNull {
                (it.name ?: "").contains(pk, true) || it.brand.name.equals(pk, true)
            }?.let { events.onAutoPick(it.device) }
        }
    }

    /** Bluetooth is off — scanning would silently find nothing, so ask the user to turn it on and resume
     *  the scan when they return (via [enableBtLauncher]). Falls back to the BT settings screen if the
     *  in-app enable request can't run (e.g. BLUETOOTH_CONNECT not yet granted on API 31+). */
    private fun promptEnableBluetooth(select: Boolean, pick: String?) {
        logLine("Bluetooth is OFF — prompting to enable.")
        AlertDialog.Builder(host.activity)
            .setTitle(R.string.bluetooth_off_title)
            .setMessage(R.string.bluetooth_off_message)
            .setNegativeButton(R.string.cancel) { _, _ -> blocked(ScanBlock.BLUETOOTH_OFF) }
            .setOnCancelListener { blocked(ScanBlock.BLUETOOTH_OFF) }
            .setPositiveButton(R.string.turn_on) { _, _ ->
                pendingScan = select to pick
                runCatching { enableBtLauncher.launch(android.content.Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                    .onFailure {
                        logLine("BT enable request failed (${it.javaClass.simpleName}) — opening settings.")
                        runCatching { enableBtLauncher.launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                            .onFailure { pendingScan = null; blocked(ScanBlock.BLUETOOTH_OFF) }
                    }
            }
            .show()
    }

    private fun requiredPerms(): List<String> =
        if (Build.VERSION.SDK_INT >= 31) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun onPermissionResult(permissions: Array<out String>, grantResults: IntArray) {
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            start(select = true)
        } else {
            logLine("Permissions denied — cannot scan.")
            val permanent = grantResults.indices.any {
                grantResults[it] != PackageManager.PERMISSION_GRANTED &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(host.activity, permissions[it])
            }
            blocked(if (permanent) ScanBlock.PERMISSION_PERMANENT else ScanBlock.PERMISSION)
        }
    }

    private fun recordHit(device: BluetoothDevice, rssi: Int, name: String?, modelId: Int?) {
        val addr = device.address
        // Brand matters, not just the model id: the Xtra rebrand shares model 0x0015 with the DJI
        // Osmo Action 5 Pro but uses a different datalink port. Its OUI gives it away.
        // modelId is non-null only when the DJI company id was in the advertisement (OsmoScanner sets
        // it inside that match), so it doubles as the robust "this is a DJI device" signal for Brand.
        val brand = Brand.of(addr, name, djiCid = modelId != null)
        val model = CameraModel.resolve(modelId, name, brand)
        if (discovered.put(addr, ScannedCamera(device, name, brand, rssi, modelId, model)) == null) {
            logLine("found ${model.name} [$brand] (${name ?: addr}) rssi=$rssi" +
                if (!model.verified) "  🧪" else "")
            host.main.post { events.onCamerasChanged() }
            // App Shortcut target just appeared — connect immediately, no tap, as onCamRowClick would.
            if (!connecting() && addr.equals(autoPickMac, ignoreCase = true)) {
                autoPickMac = null
                host.main.post { events.onShortcutCameraSeen(addr) }
            }
        }
    }

}
