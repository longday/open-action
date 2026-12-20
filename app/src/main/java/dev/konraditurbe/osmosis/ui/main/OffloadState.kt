package dev.konraditurbe.osmosis.ui.main

import dev.konraditurbe.osmosis.ble.Brand
import dev.konraditurbe.osmosis.ble.CameraModel
import dev.konraditurbe.osmosis.net.BindFailure

internal class OffloadState {
    var connecting = false
    var network = CameraNetwork()
        private set

    fun clearNetwork() {
        network.close()
        network = CameraNetwork()
    }
    /** True once the first join has kicked off startDatalink; a later join is a rejoin, not a start. */
    var datalinkStarted = false
    /** Why the process is not bound to the camera network, or null when it is. See [BindFailure]. */
    var cameraBindFailure: BindFailure? = null
    /** The datalink never answered on this join: reportUnreachable ran, and a rejoin would be pointless. */
    var cameraUnreachable = false

    // End-to-end offload: BLE-pair -> wake AP -> join WiFi -> probe manifest.
    var offloadMode = false
    var offloadSsid = ""
    var offloadPass = ""
    var offloadTriggered = false
    var brand = Brand.UNKNOWN
    var model = CameraModel.DEFAULT
    var modelId: Int? = null
    var address: String? = null

    // WiFi credentials over BLE: the camera hands out its own AP SSID + passphrase when asked
    // (0x07/0x07 = SSID, 0x07/0x0e = password), learned from the official app's BLE trace. We query
    // them right after pairing so no manual password entry is needed; a saved-password / prompt path
    // is the fallback for models that don't answer.
    var credsRequested = false

    /** DJI's `LctActivateState`, off the camera's own 0x00/0x32 push. -1 until it says. */
    var activateState = -1

    /** DJI's `LctActivateState` enum, from Mimo's `LctActivateState.java`. */
    fun activateStateName(s: Int) = when (s) {
        0 -> "not activated"; 1 -> "activated"; 2 -> "uninitialized"; 3 -> "factory activated"
        0xFFFE -> "not supported"; else -> "unknown ($s)"
    }

    /** True only when the camera has said, in its own words, that it isn't activated yet. */
    fun saysNotActivated() = activateState == 0 || activateState == 2

    // The Osmo 360 AP is marked WPA3-SAE, but some phones (e.g. Android 10 tablets) fail to SAE-join
    // it; on that failure we retry the same AP as WPA2 once before giving up. One-shot per offload.
    var wpa3FallbackDone = false
    val reqSeen = HashSet<Int>() // inbound request types already logged
    var lastPairStatus = -99

    fun resetForTeardown() {
        offloadMode = false; offloadTriggered = false; connecting = false
        // A stale datalinkStarted would make the next session's first join look like a rejoin and skip
        // startDatalink entirely, leaving the camera connected with no grid.
        clearNetwork()
        datalinkStarted = false
        // GATT close() cancels the gatt callback, so onDisconnected won't fire to reset these — do it
        // here, or the next camera's pairing/REQ replies get mis-deduped against the last camera's state.
        lastPairStatus = -99; credsRequested = false; activateState = -1; reqSeen.clear()
    }
}
