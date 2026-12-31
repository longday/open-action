package io.longday.openaction.ui.main

import android.os.SystemClock
import io.longday.openaction.net.ParkedCamera
import io.longday.openaction.rsdk.GpsSyncState.Phase
import io.longday.openaction.cameraPrefs
import io.longday.openaction.R
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.drone.DronePairing
import io.longday.openaction.duml.DjiPairMessagePayload
import io.longday.openaction.duml.OsmoCommands
import io.longday.openaction.stream.RtmpStreamer
import io.longday.openaction.stream.StreamReadings
import io.longday.openaction.stream.StreamStartup
import io.longday.openaction.stream.StreamStep
import io.longday.openaction.ui.CamRow

/** A missing profile is reserved for the standalone Stop path. */
internal fun streamSettings(
    profile: StreamProfile?, resolutionByte: Int, bitrateKbps: Int, eisByte: Int?,
    action5Pro: Boolean, pin: String, identifier: String,
) = RtmpStreamer.StreamSettings(
    stopOnly = profile == null,
    ssid = profile?.ssid.orEmpty(),
    psk = profile?.password.orEmpty(),
    url = profile?.url.orEmpty(),
    resolutionByte = resolutionByte,
    bitrateKbps = bitrateKbps,
    // Mimo exposes no frame-rate setting; 30 is its default and djictl's.
    fpsByte = OsmoCommands.STREAM_FPS_30,
    eisByte = eisByte,
    action5Pro = action5Pro,
    pin = pin,
    identifier = identifier,
)

internal class RtmpCoordinator(
    private val host: MainHost,
    private val guards: RowGuards,
    private val pinOverride: String?,
    private val events: Events,
) {
    class Events(
        val stateChanged: () -> Unit,
        /** Free space and recording time change every second and show only on the stream screen. */
        val readingsChanged: () -> Unit,
        val ended: (String) -> Unit,
    )

    private val sessions = StreamSessions()
    private var startup: StreamStartup? = null
    fun startupFor(address: String) = startup?.takeIf { rtmpRow?.mac.equals(address, true) }
    val holdsLink get() = rtmpBusy || rtmpStreaming
    var stopping = false
        private set
    private var afterStop: (() -> Unit)? = null
    private var onShutdown: (() -> Unit)? = null

    // Exit waits for BLE teardown even when the camera never acknowledges Stop.
    fun shutdown(done: () -> Unit) {
        if (rtmp == null) return done()
        onShutdown = done
        stop()
    }

    /** [onStopped] runs only when the camera confirms that it no longer streams. */
    fun stop(onStopped: (() -> Unit)? = null) {
        val current = rtmp ?: return
        if (stopping) {
            if (onStopped != null) afterStop = onStopped
            return
        }
        stopping = true
        afterStop = onStopped
        startup?.cancel(SystemClock.elapsedRealtime())
        current.stop()
        if (host.isUiAlive) events.stateChanged()
    }

    /** Live RTMP session, if any. One at a time: it owns the camera's BLE link while it runs. */
    private var rtmp: RtmpStreamer? = null
    var rtmpBusy = false
        private set
    var rtmpStreaming = false
        private set
    private var readings = StreamReadings()
    fun holds(address: String) = holdsLink && rtmpRow?.mac.equals(address, true)
    /** Live until the stop is confirmed or given up. */
    fun phaseFor(address: String): Phase? = when {
        !holds(address) -> null
        rtmpStreaming -> Phase.ACTIVE
        else -> Phase.STARTING
    }
    fun liveFor(address: String) = rtmpStreaming && !stopping && rtmpRow?.mac.equals(address, true)
    fun readingsFor(address: String) = readings.takeIf { liveFor(address) }
    private var rtmpHost = ""
    private var receiverWarning = false

    /** The streamer's latest step. */
    var rtmpStep = ""
        private set

    /** The camera the current stream uses. */
    var rtmpRow: CamRow? = null
        private set

    fun lastResult(address: String): String? = sessions.failure?.takeIf { rtmpRow?.mac.equals(address, true) }

    fun statusFor(address: String, battery: Boolean = true): String? {
        if (!holdsLink || !rtmpRow?.mac.equals(address, true)) return null
        if (stopping) return host.activity.getString(R.string.stream_stopping)
        if (!rtmpStreaming) return rtmpStep
        val charge = readings.battery?.takeIf { battery }?.let { " · " + host.activity.getString(R.string.rtmp_battery, it) }.orEmpty()
        val message = if (receiverWarning) R.string.stream_receiver_warning else R.string.stream_live
        return host.activity.getString(message, rtmpHost) + charge
    }

    private fun rtmpPref(key: String, def: String) =
        host.activity.cameraPrefs.getString(key, def).orEmpty()

    fun start(r: CamRow, profile: StreamProfile) = connect(r, profile)

    fun stopExisting(r: CamRow) = connect(r, null)

    private fun connect(r: CamRow, profile: StreamProfile?) {
        if (!r.model.livestream || guards.sessionBlocked()) return
        val dev = r.device ?: return
        ParkedCamera.close()
        val resolutionByte = OsmoCommands.STREAM_RESOLUTIONS[rtmpPref("rtmp_res", RtmpForm.DEFAULT_STREAM_RESOLUTION)] ?: 0x0A
        val bitrateKbps = RtmpForm.qualities[rtmpPref("rtmp_quality", RtmpForm.DEFAULT_STREAM_QUALITY)] ?: 6000
        val eisByte = if (r.model.djiStreamType == CameraModel.DJI_TYPE_NONE) null
            else OsmoCommands.STREAM_EIS[rtmpPref("rtmp_eis", "Off")]
        val settings = streamSettings(
            profile, resolutionByte, bitrateKbps, eisByte,
            action5Pro = r.model.djiStreamType == CameraModel.DJI_TYPE_ACTION5_PRO,
            pin = pinOverride ?: r.model.pairingToken,
            identifier = if (r.model.isDrone) {
                DronePairing.identifier(host.activity.cameraPrefs)
            } else {
                DjiPairMessagePayload.DEFAULT_IDENTIFIER
            },
        )
        rtmpHost = streamHost(settings.url)
        receiverWarning = false
        rtmpRow = r
        logLine(if (settings.stopOnly) "RTMP: stop only" else "RTMP: starting at ${bitrateKbps}kbps")
        startup = profile?.let { StreamStartup(it.name, eisByte != null, SystemClock.elapsedRealtime()) }
        rtmpBusy = true
        rtmpStreaming = false
        readings = StreamReadings()
        rtmp = RtmpStreamer(host.activity, rtmpListenerFor(sessions.begin()))
        rtmpStep = if (settings.stopOnly) host.activity.getString(R.string.stream_pairing)
            else host.activity.getString(R.string.rtmp_starting, r.name ?: r.model.name)
        events.stateChanged()
        rtmp?.start(dev, settings)
    }

    private fun rtmpListenerFor(session: Int) = object : RtmpStreamer.Listener {
        private fun live() = sessions.accepts(session)

        override fun onLog(s: String) = logLine(s)

        override fun onStep(step: StreamStep, awaitingApproval: Boolean) {
            val now = SystemClock.elapsedRealtime()
            host.main.post {
                if (!live() || stopping || startup?.advance(step, now, awaitingApproval) == false) return@post
                rtmpStep = host.activity.getString(when (step) {
                    StreamStep.BLUETOOTH -> return@post // Already displayed at connect.
                    StreamStep.PAIRING -> if (awaitingApproval) R.string.pairing_approval_message else R.string.stream_pairing
                    StreamStep.PREPARATION -> R.string.stream_preparing
                    StreamStep.WIFI -> R.string.stream_join
                    StreamStep.STABILIZATION -> R.string.rtmp_eis
                    StreamStep.CONFIGURATION -> R.string.stream_configuring
                    StreamStep.START_ACK -> R.string.stream_starting
                })
                events.stateChanged()
            }
        }

        // StreamCommands delivers these callbacks on the main looper.
        override fun onStreaming() {
            if (!live() || stopping) return
            startup?.acknowledgeStart(SystemClock.elapsedRealtime())
            rtmpBusy = false
            rtmpStreaming = true
            events.stateChanged()
        }

        override fun onStopAttempt() {
            if (!live() || stopping) return
            // Automatic recovery after Start failed. Do not charge Stop retries to startup.
            startup?.fail(SystemClock.elapsedRealtime())
            rtmpStep = host.activity.getString(R.string.stream_stopping)
            events.stateChanged()
        }

        override fun onReceiverWarning() {
            host.main.post {
                if (!live() || receiverWarning) return@post
                receiverWarning = true
                events.stateChanged()
            }
        }

        override fun onReadings(readings: StreamReadings) {
            host.main.post {
                if (!live()) return@post
                val charge = this@RtmpCoordinator.readings.battery
                this@RtmpCoordinator.readings = readings
                if (!host.isUiAlive) return@post
                if (charge != readings.battery) events.stateChanged() else events.readingsChanged()
            }
        }

        override fun onStopSent() {
            if (!live() || stopping) return
            stopping = true
            if (host.isUiAlive) events.stateChanged()
        }

        override fun onDone(reason: String?, canResume: Boolean) {
            val now = SystemClock.elapsedRealtime()
            host.main.post {
                if (!sessions.finish(session, reason)) return@post
                startup?.fail(now)
                val resume = afterStop
                afterStop = null
                stopping = false
                rtmpBusy = false
                rtmpStreaming = false
                readings = StreamReadings()
                rtmp = null
                if (!host.isUiAlive) return@post
                onShutdown?.let { done ->
                    onShutdown = null
                    done()
                    return@post
                }
                events.stateChanged()
                if (reason != null) host.toast(reason)
                if (resume != null && canResume) resume()
                else events.ended(checkNotNull(rtmpRow).mac)
            }
        }
    }
}
