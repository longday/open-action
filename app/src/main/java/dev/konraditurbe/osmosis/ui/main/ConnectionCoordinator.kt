package dev.konraditurbe.osmosis.ui.main

import android.bluetooth.BluetoothDevice
import android.view.View
import com.google.android.material.progressindicator.LinearProgressIndicator
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.ble.Brand
import dev.konraditurbe.osmosis.ble.CameraModel
import dev.konraditurbe.osmosis.ble.GattClient
import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.core.CameraStatus
import dev.konraditurbe.osmosis.core.MediaSession
import dev.konraditurbe.osmosis.rsdk.GpsSyncState
import dev.konraditurbe.osmosis.ui.CameraShortcuts
import dev.konraditurbe.osmosis.ui.StatusPillView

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
    transfer: TransferGate,
    storage: MediaStorageResolver,
) : CameraSessionInfo {
    class Events(
        val mediaListed: (List<CameraFile>, Boolean) -> Unit,
        val autoImport: (List<CameraFile>, Int) -> Unit,
        val resumeAfterRejoin: () -> Unit,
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
    val wifiUp get() = offload.wifiUp
    val resumePending get() = offload.resumeDownloadOnRejoin
    val gattHeld get() = gattClient != null

    private val dialogs = OffloadDialogs(host, offload, ::pillName) { gattClient?.disconnect() }
    private val pairing = BlePairingFlow(host, offload, dialogs, wifi, nav, { gattClient },
        ::setConnectProgress, ::linkLost, hooks.pin)

    init {
        wifi.bind(offload, this, dialogs, storage, transfer, hooks, events,
            { gattClient }, { pairing.bleDroneSerial }, ::setConnectProgress, ::onCameraStatus,
            { datalink = it })
    }

    fun onScanStarting() { offload.connecting = false }

    fun consumeResume(): Boolean {
        if (!offload.resumeDownloadOnRejoin || !offload.wifiUp) return false
        offload.resumeDownloadOnRejoin = false
        return true
    }

    fun onMediaListed() {
        setConnectProgress(100) // first media in — connection complete
        offload.address?.let {
            roster.saved.save(it, offload.offloadSsid, offload.modelId)
            CameraShortcuts.refresh(host.activity)   // just connected → float this camera to the top of the shortcuts
        }
    }

    private fun linkLost() {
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
        gattClient?.disconnect()
        gattClient?.close()
        wifi.release()
    }

    /** Drop any live WiFi-offload session (BLE GATT + datalink + WiFi request) so the R-SDK GPS flow
     *  can take the camera's single BLE link without contention. Safe to call when nothing is active. */
    fun teardown() {
        pairing.stopKeepalive()
        dev.konraditurbe.osmosis.net.Highlights.provider = null
        dev.konraditurbe.osmosis.net.PreviewNav.clear()
        wifi.closePending()
        datalink?.close(); datalink = null
        wifi.clearJoiner()
        gattClient?.disconnect(); gattClient?.close(); gattClient = null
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
        // Pairing token is per-device: a drone only releases its WiFi creds to "DJI FLY", cameras to
        // "osmo". An explicit `--es pin` (pinOverride) still wins, for testing.
        pairing.selectToken(offload.model)
        // No up-front password prompt: the camera hands us the passphrase over BLE after pairing
        // (see onPaired). savedPassFor seeds the fallback for models that don't expose it.
        connectAndOffload(device)
    }

    private fun connectAndOffload(device: BluetoothDevice) {
        teardown()   // fully release any prior camera (GATT, datalink, WiFi, keepalive) first —
                            // a leaked GATT/keepalive from the last camera otherwise stalls this connect
        offload.offloadPass = dialogs.savedPassFor(device.address)
        offload.offloadMode = true
        offload.offloadTriggered = false
        offload.credsRequested = false
        offload.activateState = -1
        offload.wpa3FallbackDone = false
        offload.connecting = true
        setConnectProgress(3) // tap → offload.connecting
        logLine("OFFLOAD [${offload.brand}] ${offload.offloadSsid} (${device.address})")
        // No wake broadcast here: an HCI snoop of Mimo waking a sleeping Nano showed it never
        // advertises. The sleeping camera keeps advertising ADV_IND itself, and Mimo simply connects
        // and drives it with DUML (0x00/0x2b -> pair -> 0x53/0x10). That's the sequence we follow in
        // onReady/onPaired. (DJI also documents a 'WKP' wake *broadcast*; an HCI snoop proved Mimo
        // never advertises, so it isn't used here — see MEDIA_PROTOCOL.md § "Waking a sleeping camera".)
        val gc = GattClient(host.activity, pairing)
        gattClient = gc
        gc.connect(device)
    }

    override fun pillName() = "${offload.model.name} ${offload.offloadSsid.substringAfterLast('-', "")}".trim()

    /** Live camera status → refresh the pill (only while the gallery is showing). */
    private fun onCameraStatus(s: CameraStatus) {
        currentStatus = s
        if (nav.galleryVisible)
            statusPill.render(pillName(), host.activity.getString(R.string.connected_wifi), s, showPower = isNano())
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
