package dev.konraditurbe.osmosis.ui.main

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.ble.Brand
import dev.konraditurbe.osmosis.ble.CameraModel
import dev.konraditurbe.osmosis.ble.OsmoScanner
import dev.konraditurbe.osmosis.ui.CamRow
import dev.konraditurbe.osmosis.ui.CameraShortcuts

internal data class ScannedCamera(val device: BluetoothDevice, val name: String?, val brand: Brand, val rssi: Int, val modelId: Int?, val model: CameraModel)

internal interface ScanResults {
    val isScanning: Boolean
    fun lookup(mac: String): ScannedCamera?
    fun all(): List<ScannedCamera>
    fun modelIdFor(mac: String): Int?
}

internal class ScanCoordinator(private val host: MainHost) : OsmoScanner.Listener, ScanResults {
    private var btAdapter: BluetoothAdapter? = null
    private var scanner: OsmoScanner? = null
    // The scan the user asked for, held while we send them to enable Bluetooth; resumed when they return.
    private var pendingScan: Pair<Boolean, String?>? = null
    private val enableBtLauncher = host.activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (btAdapter?.isEnabled == true) pendingScan?.let { (sel, pk) -> pendingScan = null; start(sel, pk) }
        else logLine("Bluetooth still off — tap Rescan once it's on.")
    }
    private val discovered = LinkedHashMap<String, ScannedCamera>()
    private var autoPick: String? = null
    // MAC of a camera launched from a launcher App Shortcut: connect the moment it advertises, no tap
    // (see CameraShortcuts / onHit). Cleared once consumed.
    private var autoPickMac: String? = null

    class Events(
        val onScanStarting: () -> Unit,
        val onCamerasChanged: () -> Unit,
        val onScanStateChanged: () -> Unit,
        val onAutoPick: (BluetoothDevice) -> Unit,
        val onShortcutCameraSeen: (String) -> Unit,
    )

    val hasPendingScan get() = pendingScan != null
    override val isScanning get() = scanner?.isScanning() == true
    override fun lookup(mac: String) = discovered[mac]
    override fun all() = discovered.values.toList()
    override fun modelIdFor(mac: String) = discovered[mac]?.modelId

    private lateinit var selectorHint: TextView
    private lateinit var connecting: () -> Boolean
    private lateinit var events: Events

    fun bind(
        selectorHint: TextView,
        connecting: () -> Boolean,
        events: Events,
    ) {
        this.selectorHint = selectorHint
        this.connecting = connecting
        this.events = events
        btAdapter = (host.activity.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    }

    fun armShortcut(mac: String) { autoPickMac = mac }
    fun onDestroy() { scanner?.stop() }

    fun renderHint(savedRows: List<CamRow>, newRows: List<CamRow>) {
        if (!isScanning) {
            selectorHint.text = if (savedRows.isEmpty() && newRows.isEmpty()) host.activity.getString(R.string.no_cameras_hint)
            else host.activity.getString(R.string.cameras_in_range, savedRows.count { it.inRange }, savedRows.size, newRows.size)
        }
    }

    /** Scan ~4s for DJI/Xtra cameras (bonds aren't reliable for these), then feed the selector list. */
    fun start(select: Boolean, pick: String? = null) {
        val adapter = btAdapter ?: run { logLine("No Bluetooth adapter."); host.toast(host.activity.getString(R.string.no_bluetooth)); return }
        val missing = requiredPerms().filter {
            ContextCompat.checkSelfPermission(host.activity, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(host.activity, missing.toTypedArray(), MainRequestCodes.REQ_PERMS)
            return
        }
        if (!adapter.isEnabled) { promptEnableBluetooth(select, pick); return }
        scanner?.stop()
        autoPick = pick
        discovered.clear()
        events.onScanStarting()
        selectorHint.text = host.activity.getString(R.string.scanning)
        events.onCamerasChanged()
        val s = OsmoScanner(adapter, this); scanner = s; s.start()
        events.onScanStateChanged()
        host.main.postDelayed({
            s.stop()
            if (scanner !== s) return@postDelayed
            if (connecting()) return@postDelayed // auto-pick already connected
            events.onCamerasChanged()
            // Test-hook auto-pick (`--es pick <name|brand>`) connects without a tap.
            autoPick?.let { pk ->
                discovered.values.firstOrNull {
                    (it.name ?: "").contains(pk, true) || it.brand.name.equals(pk, true)
                }?.let { events.onAutoPick(it.device) }
            }
        }, SCAN_WINDOW_MS)
    }

    /** Bluetooth is off — scanning would silently find nothing, so ask the user to turn it on and resume
     *  the scan when they return (via [enableBtLauncher]). Falls back to the BT settings screen if the
     *  in-app enable request can't run (e.g. BLUETOOTH_CONNECT not yet granted on API 31+). */
    private fun promptEnableBluetooth(select: Boolean, pick: String?) {
        logLine("Bluetooth is OFF — prompting to enable.")
        AlertDialog.Builder(host.activity)
            .setTitle(R.string.bluetooth_off_title)
            .setMessage(R.string.bluetooth_off_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.turn_on) { _, _ ->
                pendingScan = select to pick
                runCatching { enableBtLauncher.launch(android.content.Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                    .onFailure {
                        logLine("BT enable request failed (${it.javaClass.simpleName}) — opening settings.")
                        runCatching { host.activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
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

    fun onPermissionResult(grantResults: IntArray) {
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            start(select = true)
        } else {
            logLine("Permissions denied — cannot scan.")
        }
    }

    override fun onHit(device: BluetoothDevice, rssi: Int, name: String?, modelGuess: String?, modelId: Int?) {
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

    override fun onLog(s: String) = logLine(s)

    private companion object {
        const val SCAN_WINDOW_MS = 4000L
    }
}
