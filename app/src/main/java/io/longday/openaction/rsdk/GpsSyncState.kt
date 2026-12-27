package io.longday.openaction.rsdk

import android.os.SystemClock
import io.longday.openaction.core.LaunchReconnect
import java.util.concurrent.CopyOnWriteArraySet

/**
 * In-process bus for the GPS-sync foreground service's lifecycle. The R-SDK GPS flow and the WiFi
 * media-offload flow both drive one BLE GATT link to the same camera, and running them at once is
 * exactly what produced the disconnection / "camera says remote connected but the app can't find it"
 * reports in the field. So the UI has to lock media browsing while a GPS link is bound to a camera —
 * and to do that it needs to observe the service's state. [GpsService] is the sole writer; the UI
 * observes via [addListener].
 */
object GpsSyncState {
    enum class Phase {
        STOPPED,   // no GPS-sync service running
        STARTING,  // service up, R-SDK handshaking (not yet bound to the camera)
        RECONNECTING, // bounded retries after an established link drops
        ACTIVE,    // R-SDK bound to the camera and streaming GPS — media browsing must be blocked
    }

    fun interface Listener { fun onGpsSyncState(phase: Phase, cameraName: String?) }

    enum class FailureKind {
        FOREGROUND_DENIED, FOREGROUND_NOT_ALLOWED, BLUETOOTH_UNAVAILABLE, CONNECT_FAILED, LINK_LOST, LOCATION_UNAVAILABLE,
    }
    class Failure internal constructor(
        val kind: FailureKind,
        val cameraName: String? = null,
        internal val retryTarget: RemoteCameraTarget? = null,
    ) {
        companion object {
            internal fun connectFailed(camera: RemoteCameraTarget) =
                Failure(FailureKind.CONNECT_FAILED, camera.name, camera)
        }
    }
    fun interface FailureListener { fun onFailure(failure: Failure) }

    // Unlike phase changes, failures must never replay when a screen attaches.
    private val failureListeners = CopyOnWriteArraySet<FailureListener>()
    fun addFailureListener(listener: FailureListener) { failureListeners.add(listener) }
    fun removeFailureListener(listener: FailureListener) { failureListeners.remove(listener) }
    internal fun reportFailure(failure: Failure) { failureListeners.forEach { it.onFailure(failure) } }

    internal fun connectionFailed(camera: RemoteCameraTarget, launch: LaunchReconnect.Recovery.Attempt?) {
        if (launch == null) reportFailure(Failure.connectFailed(camera))
        else LaunchReconnect.recovery.fail(launch)
    }

    @Volatile var phase: Phase = Phase.STOPPED; private set
    @Volatile var cameraName: String? = null; private set
    @Volatile var selectedAddress: String? = null; private set
    @Volatile var peers: Map<String, Phase> = emptyMap()
        private set(value) {
            if (field != value) durations.transition(field, value, SystemClock.elapsedRealtime())
            field = value
        }

    // Track service transitions even while the library is hidden or the activity is recreated.
    internal val durations = PhaseTimes()

    internal class PhaseTimes {
        private val starts = mutableMapOf<String, Long>()

        fun since(address: String, now: Long): Long = starts.getOrPut(address) { now }

        fun transition(previous: Map<String, Phase>, next: Map<String, Phase>, now: Long) {
            for ((address, phase) in next) {
                if (previous[address] != phase) starts[address] = now
            }
            for (address in previous.keys) {
                if (address !in next) starts[address] = now
            }
        }
    }

    /** True once the R-SDK link is bound to the camera — the point past which offload must not start. */
    val locked: Boolean get() = phase != Phase.STOPPED

    data class RemoteStatus(
        val mode: String? = null, val recording: Boolean? = null,
        val cameraBattery: Int? = null, val recordSeconds: Int? = null,
        val shootingDetails: String? = null, val sdRemainingMb: Long? = null,
        val preRecording: Boolean = false,
        val remainingPhotos: Long? = null, val remainingRecordingSeconds: Long? = null,
        val cameraTemperature: Int? = null,
    )

    @Volatile var remoteStatus = RemoteStatus(); private set

    fun updateRemoteStatus(mode: String?, recording: Boolean?, cameraBattery: Int? = null, recordSeconds: Int? = null) {
        updateRemoteStatus(RemoteStatus(mode, recording, cameraBattery, recordSeconds))
    }

    internal fun updateRemoteStatus(next: RemoteStatus) {
        if (phase != Phase.ACTIVE) return
        if (remoteStatus == next) return
        remoteStatus = next
        listeners.forEach { it.onGpsSyncState(phase, cameraName) }
    }

    private val listeners = CopyOnWriteArraySet<Listener>()

    internal fun readingsChanged() {
        listeners.forEach { it.onGpsSyncState(phase, cameraName) }
    }

    internal fun setSelected(newPhase: Phase, name: String, address: String, activePeers: Map<String, Phase>,
        telemetry: RemoteStatus) {
        val nextTelemetry = if (newPhase == Phase.ACTIVE) telemetry else RemoteStatus()
        if (phase == newPhase && cameraName == name && selectedAddress == address &&
            peers == activePeers && remoteStatus == nextTelemetry) return
        selectedAddress = address
        peers = activePeers
        phase = newPhase
        cameraName = name
        remoteStatus = nextTelemetry
        listeners.forEach { it.onGpsSyncState(newPhase, name) }
    }

    /** Called by [GpsService] only. Fires listeners synchronously; the UI marshals to the main thread. */
    fun set(newPhase: Phase, name: String? = cameraName) {
        if (newPhase != Phase.ACTIVE) remoteStatus = RemoteStatus()
        if (newPhase == Phase.STOPPED) {
            selectedAddress = null
            peers = emptyMap()
        }
        phase = newPhase
        cameraName = if (newPhase == Phase.STOPPED) null else name
        listeners.forEach { it.onGpsSyncState(phase, cameraName) }
    }

    /** Register [l] and immediately deliver the current state so a returning UI restores its lock. */
    fun addListener(l: Listener) { listeners.add(l); l.onGpsSyncState(phase, cameraName) }
    fun removeListener(l: Listener) { listeners.remove(l) }
}
