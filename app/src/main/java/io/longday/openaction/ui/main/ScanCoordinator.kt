package io.longday.openaction.ui.main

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
import io.longday.openaction.core.LaunchReconnect
import io.longday.openaction.core.ScanAction
import io.longday.openaction.core.ScanBlock
import io.longday.openaction.core.ScanDiagnosis
import io.longday.openaction.core.ScanRequests
import io.longday.openaction.core.ScanRequests.Gate
import io.longday.openaction.core.ScanRequests.Request
import io.longday.openaction.core.ScanStatus
import io.longday.openaction.core.ScanPhase
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.longday.openaction.R
import io.longday.openaction.ble.Brand
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.ble.OsmoScanner
import io.longday.openaction.ui.CamRow
import io.longday.openaction.ui.CameraShortcuts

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
    private val requests = ScanRequests()
    private var bluetoothDialog: AlertDialog? = null
    private var permissionInFlight = false
    private val enableBtLauncher = host.activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val request = requests.resume(Gate.BLUETOOTH) ?: return@registerForActivityResult
        if (btAdapter?.isEnabled == true) prepare(request)
        else {
            logLine("Bluetooth still off — tap Rescan once it's on.")
            blocked(ScanBlock.BLUETOOTH_OFF)
        }
    }
    private val discovered = LinkedHashMap<String, ScannedCamera>()
    // MAC of a camera launched from a launcher App Shortcut: connect the moment it advertises, no tap
    // (see CameraShortcuts / onHit). Cleared once consumed.
    private var autoPickMac: String? = null

    class Events(
        val onScanStarting: () -> Unit,
        val onCamerasChanged: () -> Unit,
        val onAutoPick: (BluetoothDevice) -> Unit,
        val onShortcutCameraSeen: (String) -> Unit,
        val onFilesReady: (String) -> Unit,
        val canWatch: () -> Boolean,
        val onPresence: (Set<String>) -> Unit,
    )

    val hasPendingScan get() = requests.current != null && !isScanning
    val pendingFiles get() = requests.current?.files
    var missingFiles: String? = null
        private set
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

    // Separate from user discovery: no permission dialogs, list resets or stale gallery hits.
    var watching = false
        private set
    private var window: OsmoScanner? = null
    private val seen = mutableSetOf<String>()
    private val nextWindow = Runnable { watch() }
    private val endWindow = Runnable {
        when {
            !events.canWatch() -> pauseWatch()
            !readyForWatch() -> finishWindow(success = false)
            !continuous -> finishWindow(success = true)
            else -> {
                // Only the presence accounting rolls over. Keep the same Android scan registered.
                if (!LaunchReconnect.presence.allowed(watchTargets.single())) events.onPresence(seen)
                seen.clear()
                scheduleWindowEnd()
            }
        }
    }

    private fun scheduleWindowEnd() {
        host.main.postDelayed(endWindow, OsmoScanner.SCAN_WINDOW_MS)
    }

    private var watchTargets = emptySet<String>()
    private var continuous = false

    fun updateWatch(targets: Set<String>, continuous: Boolean) {
        if (!::events.isInitialized) return
        if (watchTargets != targets || this.continuous != continuous) {
            if (watching) pauseWatch()
            watchTargets = targets
            this.continuous = continuous
        }
        if (targets.isEmpty() || !events.canWatch()) {
            if (watching) pauseWatch()
        } else if (!watching) {
            watching = true
            host.main.postDelayed(nextWindow, if (continuous) 0L else 1000L)
        }
    }

    fun pauseWatch() {
        watching = false
        host.main.removeCallbacks(nextWindow)
        host.main.removeCallbacks(endWindow)
        window?.stop()
        window = null
        LaunchReconnect.presence.interrupt()
    }

    private fun readyForWatch() = requiredPerms().all {
        ContextCompat.checkSelfPermission(host.activity, it) == PackageManager.PERMISSION_GRANTED
    } && btAdapter?.isEnabled == true && (Build.VERSION.SDK_INT >= 31 ||
        LocationManagerCompat.isLocationEnabled(host.activity.getSystemService(LocationManager::class.java)))

    private fun watch() {
        if (!events.canWatch()) return pauseWatch()
        val adapter = btAdapter ?: return pauseWatch()
        if (!readyForWatch()) return finishWindow(success = false)
        val enabled = watchTargets.mapNotNullTo(mutableSetOf(), LaunchReconnect::address)
        if (enabled.isEmpty()) return pauseWatch()
        seen.clear()
        lateinit var current: OsmoScanner
        current = OsmoScanner(adapter, object : OsmoScanner.Listener {
            override fun onLog(s: String) = Unit
            override fun onFailed(code: Int) {
                if (window === current) finishWindow(success = false)
            }
            override fun onHit(device: BluetoothDevice, rssi: Int, name: String?, modelGuess: String?, modelId: Int?) {
                if (window !== current || !seen.add(device.address)) return
                if (continuous && LaunchReconnect.presence.allowed(device.address)) finishWindow(success = true)
            }
        }, watchAddresses = enabled, continuous = continuous)
        window = current
        scheduleWindowEnd()
        current.start()
    }

    private fun finishWindow(success: Boolean) {
        host.main.removeCallbacks(endWindow)
        window?.stop()
        window = null
        if (!events.canWatch()) return pauseWatch()
        if (success && readyForWatch()) events.onPresence(seen)
        else LaunchReconnect.presence.interrupt()
        if (watching) host.main.postDelayed(nextWindow, 5000L)
    }

    fun armShortcut(mac: String) {
        cancelFiles()
        autoPickMac = mac
        CameraShortcuts.reportUsed(host.activity, mac)
    }

    fun openFiles(address: String) {
        autoPickMac = null
        replace(requests.begin(select = true, files = address))
    }

    fun cancelFiles(): Boolean {
        if (pendingFiles == null) return false
        requests.finish()
        resetScan()
        return true
    }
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

    fun onDestroy() {
        pauseWatch()
        requests.finish()
        bluetoothDialog?.dismiss()
        stopScan()
    }

    private fun blocked(reason: ScanBlock) {
        requests.finish()
        status = ScanStatus.Blocked(reason)
        events.onCamerasChanged()
    }

    fun updateStatus(savedRows: List<CamRow>, newRows: List<CamRow>) {
        if (isScanning) status = ScanStatus.Scanning(if (pendingFiles == null) discovered.size else 0)
        else if (status is ScanStatus.Scanning || status is ScanStatus.Result) {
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
        replace(requests.begin(select, pick), returning)
    }

    fun rediscoverAfterStream(address: String) {
        replace(requests.begin(select = true, afterStream = address))
    }

    fun clearObsoleteFailure(connectedAddress: String?): Boolean {
        if (!ScanDiagnosis.supersededByConnection(status, missingFiles, connectedAddress)) return false
        resetScan()
        return true
    }

    private fun resetScan() {
        missingFiles = null
        settingsScan = false
        bluetoothDialog?.dismiss()
        bluetoothDialog = null
        stopScan()
        status = null
        scanPhase = ScanPhase.NOT_STARTED
        events.onCamerasChanged()
    }

    private fun replace(request: Request, returning: Boolean = false) {
        pauseWatch()
        resetScan()
        if (requests.current === request) prepare(request, returning)
    }

    private fun prepare(request: Request, returning: Boolean = false) {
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
                ScanBlock.PERMISSION -> {
                    requests.await(Gate.PERMISSION)
                    // Android permits only one outstanding permission dialog. A replacement
                    // needing the same permissions can use its result, never the old target.
                    if (!permissionInFlight) {
                        permissionInFlight = true
                        ActivityCompat.requestPermissions(host.activity, missing.toTypedArray(), MainRequestCodes.REQ_PERMS)
                    }
                }
                ScanBlock.BLUETOOTH_OFF -> promptEnableBluetooth(request)
                else -> blocked(block)
            }
            return
        }
        // A Files search refreshes only its own row, not the results of Add.
        if (request.files == null) discovered.clear() else discovered.remove(request.files)
        lastFailure = null
        lateinit var current: OsmoScanner
        current = OsmoScanner(adapter, object : OsmoScanner.Listener {
            override fun onLog(s: String) = logLine(s)
            override fun onFailed(code: Int) {
                finishScan(current, code)
            }
            override fun onHit(device: BluetoothDevice, rssi: Int, name: String?, modelGuess: String?, modelId: Int?) {
                if (scanner === current && requests.accepts(request, device.address)) {
                    recordHit(request, device, rssi, name, modelId)
                    if (device.address.equals(request.afterStream, ignoreCase = true)) finishScan(current, null)
                }
            }
        })
        scanner = current
        scanPhase = ScanPhase.RUNNING
        status = ScanStatus.Scanning(0)
        // The legacy scan reset can tear down a connection that started during permission UI.
        if (request.files == null) events.onScanStarting()
        events.onCamerasChanged()
        if (scanner !== current) return
        // RTMP teardown releases BLE before the camera starts advertising again.
        // Keep one registration until this camera returns, not just the first nearby camera.
        val timeout = if (request.afterStream != null) 20_000L else OsmoScanner.SCAN_WINDOW_MS
        scanEnd = Runnable { finishScan(current, null) }.also { host.main.postDelayed(it, timeout) }
        current.start()
    }

    private fun finishScan(current: OsmoScanner, failureCode: Int?) {
        if (current !== scanner) return
        val request = requests.current ?: return
        requests.finish()
        stopScan()
        lastFailure = failureCode
        // An addressed search says nothing about the availability of other saved cameras.
        scanPhase = if (failureCode == null && request.files == null) ScanPhase.COMPLETED else ScanPhase.NOT_STARTED
        if (request.files != null) {
            // Other rows may still be in range, but none are results of this search.
            status = ScanDiagnosis.finish(0, 0, 0, 0, failureCode)
            if (status == ScanStatus.Empty) missingFiles = request.files
            events.onCamerasChanged()
            return
        }
        if (connecting()) {
            status = null
            events.onCamerasChanged()
            return
        }
        events.onCamerasChanged()
        request.pick?.let { pk ->
            discovered.values.firstOrNull {
                (it.name ?: "").contains(pk, true) || it.brand.name.equals(pk, true)
            }?.let { events.onAutoPick(it.device) }
        }
    }

    /** Bluetooth is off — scanning would silently find nothing, so ask the user to turn it on and resume
     *  the scan when they return (via [enableBtLauncher]). Falls back to the BT settings screen if the
     *  in-app enable request can't run (e.g. BLUETOOTH_CONNECT not yet granted on API 31+). */
    private fun promptEnableBluetooth(request: Request) {
        logLine("Bluetooth is OFF — prompting to enable.")
        fun declined() {
            if (requests.current === request) blocked(ScanBlock.BLUETOOTH_OFF)
        }
        bluetoothDialog = AlertDialog.Builder(host.activity)
            .setTitle(R.string.bluetooth_off_title)
            .setMessage(R.string.bluetooth_off_message)
            .setNegativeButton(R.string.cancel) { _, _ -> declined() }
            .setOnCancelListener { declined() }
            .setOnDismissListener { if (bluetoothDialog === it) bluetoothDialog = null }
            .setPositiveButton(R.string.turn_on) { _, _ ->
                if (requests.current !== request) return@setPositiveButton
                requests.await(Gate.BLUETOOTH)
                runCatching { enableBtLauncher.launch(android.content.Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                    .onFailure {
                        logLine("BT enable request failed (${it.javaClass.simpleName}) — opening settings.")
                        runCatching { enableBtLauncher.launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                            .onFailure { declined() }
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
        permissionInFlight = false
        val request = requests.resume(Gate.PERMISSION) ?: return
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            prepare(request)
        } else {
            logLine("Permissions denied — cannot scan.")
            val permanent = grantResults.indices.any {
                grantResults[it] != PackageManager.PERMISSION_GRANTED &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(host.activity, permissions[it])
            }
            blocked(if (permanent) ScanBlock.PERMISSION_PERMANENT else ScanBlock.PERMISSION)
        }
    }

    private fun recordHit(request: Request, device: BluetoothDevice, rssi: Int, name: String?, modelId: Int?) {
        val addr = device.address
        // Brand matters, not just the model id: the Xtra rebrand shares model 0x0015 with the DJI
        // Osmo Action 5 Pro but uses a different datalink port. Its OUI gives it away.
        // modelId is non-null only when the DJI company id was in the advertisement (OsmoScanner sets
        // it inside that match), so it doubles as the robust "this is a DJI device" signal for Brand.
        val brand = Brand.of(addr, name, djiCid = modelId != null)
        val model = CameraModel.resolve(modelId, name, brand)
        val previous = discovered.put(addr, ScannedCamera(device, name, brand, rssi, modelId, model))
        if (previous != null && request.files == null) return
        logLine("found ${model.name} [$brand] (${name ?: addr}) rssi=$rssi" +
            if (!model.verified) "  🧪" else "")
        if (request.files != null) {
            stopScan()
            status = null
            scanPhase = ScanPhase.NOT_STARTED
            events.onCamerasChanged()
            requests.consumeFiles(request, addr)?.let(events.onFilesReady)
            return
        }
        events.onCamerasChanged()
        // App Shortcut target just appeared — connect immediately, no tap, as onCamRowClick would.
        if (!connecting() && addr.equals(autoPickMac, ignoreCase = true)) {
            autoPickMac = null
            events.onShortcutCameraSeen(addr)
        }
    }

}
