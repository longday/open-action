package io.longday.openaction.ui.main

import io.longday.openaction.cameraPrefs
import io.longday.openaction.R
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.drone.DronePairing
import io.longday.openaction.duml.DjiPairMessagePayload
import io.longday.openaction.duml.OsmoCommands
import io.longday.openaction.stream.RtmpStreamer
import io.longday.openaction.ui.CamRow

internal class RtmpCoordinator(
    private val host: MainHost,
    private val guards: RowGuards,
    private val pinOverride: String?,
    private val events: Events,
) {
    class Events(
        val stateChanged: () -> Unit,
        val ended: (String) -> Unit,
    )

    private val sessions = StreamSessions()
    val holdsLink get() = rtmpBusy || rtmpStreaming
    var stopping = false
        private set
    private var afterStop: (() -> Unit)? = null

    fun stop(onStopped: (() -> Unit)? = null) {
        val current = rtmp ?: return
        if (stopping) return
        stopping = true
        afterStop = onStopped
        current.stop()
        if (host.isUiAlive) events.stateChanged()
    }

    /** Live RTMP session, if any. One at a time: it owns the camera's BLE link while it runs. */
    private var rtmp: RtmpStreamer? = null
    var rtmpBusy = false
        private set
    var rtmpStreaming = false
        private set
    var rtmpBattery = -1
        private set
    private var rtmpHost = ""
    private var receiverWarning = false

    /** What the amber banner says the stream is doing: the streamer's latest step. */
    var rtmpStep = ""
        private set

    /** The camera row the current stream uses: the banner names it, and its row wears the LIVE tag. */
    var rtmpRow: CamRow? = null
        private set

    fun lastResult(address: String): String? = sessions.failure?.takeIf { rtmpRow?.mac.equals(address, true) }

    fun statusFor(address: String): String? {
        if (!holdsLink || !rtmpRow?.mac.equals(address, true)) return null
        if (stopping) return host.activity.getString(R.string.stream_stopping)
        if (!rtmpStreaming) return rtmpStep
        val battery = if (rtmpBattery in 0..100) " · " + host.activity.getString(R.string.rtmp_battery, rtmpBattery) else ""
        val message = if (receiverWarning) R.string.stream_receiver_warning else R.string.stream_live
        return host.activity.getString(message, rtmpHost) + battery
    }

    private fun rtmpPref(key: String, def: String) =
        host.activity.cameraPrefs.getString(key, def).orEmpty()

    fun start(r: CamRow) = connect(r, stopOnly = false)

    fun stopExisting(r: CamRow) = connect(r, stopOnly = true)

    private fun connect(r: CamRow, stopOnly: Boolean) {
        if (!r.model.livestream || guards.sessionBlocked()) return
        val dev = r.device ?: return
        val ssid = rtmpPref("rtmp_ssid", "")
        val url = rtmpPref("rtmp_url", "")
        val psk = rtmpPref("rtmp_psk", "")
        val resolutionByte = OsmoCommands.STREAM_RESOLUTIONS[rtmpPref("rtmp_res", RtmpForm.DEFAULT_STREAM_RESOLUTION)] ?: 0x0A
        val bitrateKbps = RtmpForm.qualities[rtmpPref("rtmp_quality", RtmpForm.DEFAULT_STREAM_QUALITY)] ?: 6000
        val eisByte = if (r.model.djiStreamType == CameraModel.DJI_TYPE_NONE) null
            else OsmoCommands.STREAM_EIS[rtmpPref("rtmp_eis", "Off")]
        rtmpHost = streamHost(url)
        receiverWarning = false
        rtmpRow = r
        logLine(if (stopOnly) "RTMP: stop only" else "RTMP: starting at ${bitrateKbps}kbps")
        val settings = RtmpStreamer.StreamSettings(
            stopOnly = stopOnly,
            ssid = ssid,
            psk = psk,
            url = url,
            resolutionByte = resolutionByte,
            bitrateKbps = bitrateKbps,
            // Mimo exposes no frame-rate setting; 30 is its default and djictl's.
            fpsByte = OsmoCommands.STREAM_FPS_30,
            eisByte = eisByte,
            action5Pro = r.model.djiStreamType == CameraModel.DJI_TYPE_ACTION5_PRO,
            pin = pinOverride ?: r.model.pairingToken,
            identifier = if (r.model.isDrone) {
                DronePairing.identifier(host.activity.cameraPrefs)
            } else {
                DjiPairMessagePayload.DEFAULT_IDENTIFIER
            },
        )
        rtmpBusy = true
        rtmpStreaming = false
        rtmpBattery = -1
        rtmp = RtmpStreamer(host.activity, rtmpListenerFor(sessions.begin()))
        rtmpStep = if (stopOnly) host.activity.getString(R.string.stream_pairing)
            else host.activity.getString(R.string.rtmp_starting, r.name ?: r.model.name)
        events.stateChanged()
        rtmp?.start(dev, settings)
    }

    private fun rtmpListenerFor(session: Int) = object : RtmpStreamer.Listener {
        private fun live() = sessions.accepts(session)

        override fun onLog(s: String) = logLine(s)

        override fun onStep(step: String) {
            host.main.post {
                if (!live()) return@post
                rtmpStep = step
                events.stateChanged()
            }
        }

        override fun onStreaming() {
            host.main.post {
                if (!live()) return@post
                rtmpBusy = false
                rtmpStreaming = true
                events.stateChanged()
            }
        }

        override fun onReceiverWarning() {
            host.main.post {
                if (!live() || receiverWarning) return@post
                receiverWarning = true
                events.stateChanged()
            }
        }

        override fun onBattery(pct: Int) {
            host.main.post {
                if (!live() || rtmpBattery == pct) return@post
                rtmpBattery = pct
                events.stateChanged()
            }
        }

        override fun onStopSent() {
            if (!live() || stopping) return
            stopping = true
            if (host.isUiAlive) events.stateChanged()
        }

        override fun onDone(reason: String?, canResume: Boolean) {
            host.main.post {
                if (!sessions.finish(session, reason)) return@post
                val resume = afterStop
                afterStop = null
                stopping = false
                rtmpBusy = false
                rtmpStreaming = false
                rtmpBattery = -1
                rtmp = null
                if (!host.isUiAlive) return@post
                events.stateChanged()
                if (reason != null) host.toast(reason)
                if (resume != null && canResume) resume()
                else events.ended(checkNotNull(rtmpRow).mac)
            }
        }
    }
}
