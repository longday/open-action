package io.longday.openaction.ui.main

import android.bluetooth.BluetoothDevice
import android.net.Uri
import androidx.appcompat.app.AlertDialog
import io.longday.openaction.R
import io.longday.openaction.ble.Brand
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.ble.GattClient
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.CameraStatus
import io.longday.openaction.core.FileStep
import io.longday.openaction.core.MediaSession
import io.longday.openaction.nas.NasDelivery
import io.longday.openaction.nas.NasSelection
import io.longday.openaction.nas.NasTransferService
import io.longday.openaction.nas.NasWifiScan
import io.longday.openaction.net.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    private val statusPill: StatusPillView,
    private val events: Events,
    hooks: LaunchHooks,
    storage: MediaStorageResolver,
) : CameraSessionInfo {
    class Events(
        val mediaListed: (List<CameraFile>, Boolean) -> Unit,
        val opening: (String) -> Unit,
        val networkChanged: () -> Unit,
        val selectorRequested: () -> Unit,
        val linkLost: () -> Unit,
    )

    private val offload = OffloadState()
    val steps = FileConnectionPanel(host)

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
            { datalink = it }, ::retryBle)
    }

    fun onScanStarting() {
        if (offload.connecting && !offload.offloadTriggered) teardown()
        offload.connecting = false
    }

    fun onMediaListed() {
        offload.address?.let {
            roster.saved.save(it, offload.offloadSsid, offload.modelId)
            CameraShortcuts.refresh(host.activity)   // just connected → float this camera to the top of the shortcuts
        }
    }

    private fun linkLost() {
        if (offload.xtraEstablished) {
            gattClient?.let {
                host.main.removeCallbacksAndMessages(it)
                it.close()
            }
            dialogs.dismissPairingApproval()
            wifi.bleDisconnected()
            return
        }
        val device = requestedDevice
        val client = gattClient
        if (device != null && client != null) {
            val request = wifi.beginBleRecovery()
            if (request != null) {
                retryBle(request)
                return
            }
        }
        leaveGallery()
    }

    private fun retryBle(request: CameraNetwork.Request) {
        val device = requestedDevice ?: return
        val client = gattClient ?: return
        host.main.removeCallbacksAndMessages(client)
        offload.credsRequested = false
        logLine("OFFLOAD: reconnecting to the same camera")
        // Give the camera time to restart its radios. Teardown cancels both callbacks.
        host.main.postDelayed({
            if (host.isUiAlive && network.request === request) client.connect(device)
        }, client, 4_000L)
        host.main.postDelayed({
            if (host.isUiAlive && network.request === request && request.awaitingBle) {
                logLine("OFFLOAD: BLE recovery timed out")
                setupFailed()
            }
        }, client, 30_000L)
    }

    private fun leaveGallery() {
        datalink?.close()
        wifi.release()
        events.linkLost()
        nav.showSelector()
    }

    /** Only during destruction with a running transfer. The service supplies both the
     *  loss callback and the eventual close, on main. BLE stays with normal teardown. */
    fun detachTransfer(onLost: () -> Unit): AutoCloseable? {
        val link = datalink ?: return null
        val lease = wifi.detachTransfer(link, onLost) ?: return null
        datalink = null
        io.longday.openaction.net.Highlights.provider = null
        return lease
    }

    fun closeSession() {
        steps.finish(false)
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
            if (offload.xtraEstablished) linkLost() else leaveGallery()
            return
        }
        val device = requestedDevice ?: return
        teardown()
        if (!host.isUiAlive) return
        val owner = network
        retryDialog = host.showBleSetupFailure(host.activity.getString(R.string.ble_setup_offload_failed)) {
            if (owner === network && !GpsSyncState.locked) connectAndOffload(device)
        }
    }

    suspend fun beginNas(
        control: NasTransferService.Control, delivery: NasDelivery, http: HttpClient,
        choose: suspend (List<NasWifiScan.Network>) -> NasSelection?,
        confirmSend: suspend () -> Boolean,
        finished: (Uri?, NasTransferService.Failure?) -> Unit,
    ) {
        val owner = network.request
        val device = requestedDevice ?: throw java.io.IOException("Missing Files camera")
        fun checkOwner() {
            if (modelId != 0x0018 || delivery.camera != address || device !== requestedDevice ||
                owner == null || owner !== network.request || !wifiUp || network.downloads.tracking ||
                offload.cameraBindFailure != null) throw java.io.IOException("Files connection changed")
        }
        checkOwner()
        delivery.start({ path -> withContext(Dispatchers.IO) { http.head(path) } }) { batch ->
            checkOwner()
            control.begin(NasTransferService.Transfer(batch, device, delivery, choose, confirmSend, finished)) {
                // A queued foreground start must not release a replacement Files connection.
                checkOwner()
                // The album cannot be browsed without the camera network.
                if (host.isUiAlive) leaveGallery() else teardown()
            }
        }
    }

    /** Drop any live WiFi-offload session (BLE GATT + datalink + WiFi request) so the R-SDK GPS flow
     *  can take the camera's single BLE link without contention. Safe to call when nothing is active. */
    fun teardown() {
        steps.finish(false)
        releaseConnection()
    }

    private fun releaseConnection() {
        pairing.stopKeepalive()
        io.longday.openaction.net.Highlights.provider = null
        io.longday.openaction.net.PreviewNav.clear()
        wifi.closePending()
        datalink?.close(); datalink = null
        wifi.release()
        currentStatus = CameraStatus()
        releaseBle()
        offload.resetForTeardown()
    }

    private fun safeName(d: BluetoothDevice): String? = try { d.name } catch (_: SecurityException) { null }

    fun choose(device: BluetoothDevice, unrecognizedConfirmed: Boolean = false) {
        if (NasTransferService.transferring) {
            host.toast(host.activity.getString(R.string.nas_receiving))
            return
        }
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
        // Keep the addressed search in this attempt while releasing the previous radios.
        releaseConnection()
        events.opening(roster.saved.alias(device.address) ?: offload.offloadSsid)
        steps.begin(device.address, FileStep.BLUETOOTH)
        pairing.selectToken(offload.model)
        offload.offloadPass = dialogs.savedPassFor(device.address)
        offload.offloadMode = true
        offload.offloadTriggered = false
        offload.credsRequested = false
        offload.activateState = -1
        offload.wpa3FallbackDone = false
        offload.connecting = true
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

    private fun setConnectProgress(step: FileStep?) {
        when {
            step == null -> steps.finish(false)
            step == FileStep.WIFI && !steps.running -> offload.address?.let { steps.begin(it, step) }
            else -> steps.advance(step)
        }
    }
}
