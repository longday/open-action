package io.longday.openaction.ui.main

import android.bluetooth.BluetoothDevice
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.longday.openaction.R
import io.longday.openaction.ble.Brand
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.ble.GattClient
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.CameraStatus
import io.longday.openaction.core.MediaSession
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.ui.CameraShortcuts
import io.longday.openaction.ui.StatusPillView

internal val CameraNetwork.galleryLabel: Int
    get() = when (status) {
        CameraNetwork.Status.CONNECTED -> R.string.connected_wifi
        CameraNetwork.Status.RECONNECTING -> R.string.camera_wifi_reconnecting
        CameraNetwork.Status.DISCONNECTED -> R.string.camera_wifi_disconnected
    }

internal interface CameraSessionInfo {
    val model: CameraModel
    val modelId: Int?
    val brand: Brand
    val address: String?
    val ssid: String
    fun datalink(): MediaSession?
    val status: CameraStatus
    fun pillName(): String
    fun isNano(): Boolean
}

internal class ConnectionCoordinator(
    private val host: MainHost,
    private val nav: MainNavigation,
    private val scan: ScanResults,
    private val roster: CameraRoster,
    private val wifi: WifiDatalinkFlow,
    private val connectBar: LinearProgressIndicator,
    private val statusPill: StatusPillView,
    private val events: Events,
    hooks: LaunchHooks,
    storage: MediaStorageResolver,
) : CameraSessionInfo {
    class Events(
        val mediaListed: (List<CameraFile>, Boolean) -> Unit,
        val networkChanged: () -> Unit,
        val selectorRequested: () -> Unit,
        val linkLost: () -> Unit,
    )

    private val offload = OffloadState()
    private var currentStatus = CameraStatus()
    private var gattClient: GattClient? = null
    // The datalink session keeps the camera AP alive (the Action 5 sleeps its AP the moment the
    // datalink goes idle). Held open during browse/download; closed on a new offload / exit.
    private var datalink: MediaSession? = null
    override fun datalink() = datalink
    override val status get() = currentStatus
    override val model get() = offload.model
    override val modelId get() = offload.modelId
    override val brand get() = offload.brand
    override val address get() = offload.address
    override val ssid get() = offload.offloadSsid
    val connecting get() = offload.connecting
    val network get() = offload.network
    val wifiUp get() = network.connected
    val resumePending get() = network.downloads.resumePending
    val gattHeld get() = gattClient != null

    private var retryDialog: AlertDialog? = null
    private var requestedDevice: BluetoothDevice? = null
    private val dialogs = OffloadDialogs(host, offload, ::pillName, ::teardown)
    private val pairing = BlePairingFlow(host, offload, dialogs, wifi, nav, { gattClient },
        ::setConnectProgress, ::linkLost, ::setupFailed, hooks.pin)

    init {
        wifi.bind(offload, this, dialogs, storage, hooks, events,
            { gattClient }, { pairing.bleDroneSerial }, ::setConnectProgress, ::onCameraStatus,
            { datalink = it })
    }

    fun onScanStarting() {
        if (offload.connecting && !offload.offloadTriggered) teardown()
        offload.connecting = false
    }

    fun onMediaListed() {
        setConnectProgress(100) // first media in — connection complete
        offload.address?.let {
            roster.saved.save(it, offload.offloadSsid, offload.modelId)
            CameraShortcuts.refresh(host.activity)   // just connected → float this camera to the top of the shortcuts
        }
    }

    private fun linkLost() {
        val device = requestedDevice
        val client = gattClient
        if (device != null && client != null) {
            val request = wifi.beginBleRecovery()
            if (request != null) {
                host.main.removeCallbacksAndMessages(client)
                offload.credsRequested = false
                logLine("OFFLOAD: BLE lost during transfer; reconnecting to the same camera")
                // Give the camera time to restart its radios. Teardown cancels both callbacks.
                host.main.postDelayed({
                    if (host.isUiAlive && network.request === request) client.connect(device)
                }, client, 4_000L)
                host.main.postDelayed({
                    if (host.isUiAlive && network.request === request && request.awaitingBle) {
                        logLine("OFFLOAD: BLE recovery timed out")
                        leaveGallery()
                    }
                }, client, 30_000L)
                return
            }
        }
        leaveGallery()
    }

    private fun leaveGallery() {
        datalink?.close()
        wifi.release()
        events.linkLost()
        nav.showSelector()
    }

    fun closeSession() {
        pairing.stopKeepalive()
        datalink?.close()
    }

    fun releaseRadios() {
        releaseBle()
        wifi.release()
    }

    private fun releaseBle() {
        retryDialog?.dismiss()
        retryDialog = null
        requestedDevice = null
        dialogs.dismissPairingApproval()
        gattClient?.let {
            host.main.removeCallbacksAndMessages(it)
            it.close()
        }
        gattClient = null
    }

    private fun setupFailed() {
        if (network.request?.awaitingBle == true) {
            leaveGallery()
            return
        }
        val device = requestedDevice ?: return
        teardown()
        if (!host.isUiAlive) return
        retryDialog = host.showBleSetupFailure(host.activity.getString(R.string.ble_setup_offload_failed)) {
            if (!GpsSyncState.locked) connectAndOffload(device)
        }
    }

    /** Drop any live WiFi-offload session (BLE GATT + datalink + WiFi request) so the R-SDK GPS flow
     *  can take the camera's single BLE link without contention. Safe to call when nothing is active. */
    fun teardown() {
        pairing.stopKeepalive()
        io.longday.openaction.net.Highlights.provider = null
        io.longday.openaction.net.PreviewNav.clear()
        wifi.closePending()
        datalink?.close(); datalink = null
        wifi.release()
        currentStatus = CameraStatus()
        releaseBle()
        offload.resetForTeardown()
        setConnectProgress(0)
    }

    private fun safeName(d: BluetoothDevice): String? = try { d.name } catch (_: SecurityException) { null }

    fun choose(device: BluetoothDevice, unrecognizedConfirmed: Boolean = false) {
        if (GpsSyncState.locked) {
            host.toast(host.activity.getString(R.string.gps_stop_before_browse))
            return
        }
        val cam = scan.lookup(device.address)
        val brand = Brand.of(device.address, cam?.name ?: safeName(device), djiCid = cam?.modelId != null)
        val model = cam?.model ?: CameraModel.resolve(null, safeName(device), brand)
        if (!model.recognized && !unrecognizedConfirmed) {
            dialogs.warnUnrecognized(device, cam?.name ?: safeName(device), cam?.modelId) {
                choose(device, unrecognizedConfirmed = true)
            }
            return
        }
        offload.brand = brand
        offload.model = model
        offload.modelId = cam?.modelId
        offload.address = device.address
        offload.offloadSsid = cam?.name ?: safeName(device) ?: "camera"
        // No up-front password prompt: the camera hands us the passphrase over BLE after pairing
        // (see onPaired). savedPassFor seeds the fallback for models that don't expose it.
        connectAndOffload(device)
    }

    private fun connectAndOffload(device: BluetoothDevice) {
        teardown()   // fully release any prior camera (GATT, datalink, WiFi, keepalive) first —
                            // a leaked GATT/keepalive from the last camera otherwise stalls this connect
        pairing.selectToken(offload.model)
        offload.offloadPass = dialogs.savedPassFor(device.address)
        offload.offloadMode = true
        offload.offloadTriggered = false
        offload.credsRequested = false
        offload.activateState = -1
        offload.wpa3FallbackDone = false
        offload.connecting = true
        setConnectProgress(3) // tap → offload.connecting
        logLine("OFFLOAD [${offload.brand}]")
        // No wake broadcast here: an HCI snoop of Mimo waking a sleeping Nano showed it never
        // advertises. The sleeping camera keeps advertising ADV_IND itself, and Mimo simply connects
        // and drives it with DUML (0x00/0x2b -> pair -> 0x53/0x10). That's the sequence we follow in
        // onReady/onPaired. (DJI also documents a 'WKP' wake *broadcast*; an HCI snoop proved Mimo
        // never advertises, so it isn't used here — see MEDIA_PROTOCOL.md § "Waking a sleeping camera".)
        requestedDevice = device
        val gc = GattClient(host.activity, pairing, retrySetup = true)
        gattClient = gc
        gc.connect(device)
    }

    override fun pillName() = offload.address?.let(roster.saved::alias)
        ?: "${offload.model.name} ${offload.offloadSsid.substringAfterLast('-', "")}".trim()

    /** Live camera status → refresh the pill (only while the gallery is showing). */
    private fun onCameraStatus(s: CameraStatus) {
        currentStatus = s
        renderGalleryStatus()
    }

    fun renderGalleryStatus() {
        if (!nav.galleryVisible) return
        statusPill.render(pillName(), host.activity.getString(network.galleryLabel), currentStatus, isNano(), network.connected)
    }

    /** The `0x0d/0x02` power/dock frame was only mapped on the Nano, so its pill line is Nano-only. */
    override fun isNano() = offload.modelId == CameraModel.ID_OSMO_NANO

    /**
     * Connection progress shown in the selector (between the hint and the camera list), from tapping
     * a camera through pairing, WiFi join, and the datalink manifest to the first media. 0 hides it,
     * 100 completes and hides (the grid takes over).
     */
    private fun setConnectProgress(pct: Int) = host.main.post {
        // INVISIBLE, never GONE: the bar's row stays reserved so showing/hiding it doesn't shift the list.
        when {
            pct <= 0 -> connectBar.visibility = View.INVISIBLE
            pct >= 100 -> { connectBar.setProgressCompat(100, true); connectBar.visibility = View.INVISIBLE }
            else -> {
                if (connectBar.visibility != View.VISIBLE) { connectBar.visibility = View.VISIBLE; connectBar.progress = 0 }
                connectBar.setProgressCompat(pct, true)
            }
        }
    }
}
