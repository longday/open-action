package dev.konraditurbe.osmosis.ui.main

import android.bluetooth.BluetoothDevice
import android.content.Context
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.ble.CameraModel
import dev.konraditurbe.osmosis.drone.DronePairing
import dev.konraditurbe.osmosis.duml.DjiPairMessagePayload
import dev.konraditurbe.osmosis.duml.OsmoCommands
import dev.konraditurbe.osmosis.stream.RtmpStreamer
import dev.konraditurbe.osmosis.ui.CamRow

internal class RtmpCoordinator(
    private val host: MainHost,
    private val guards: RowGuards,
    private val pinOverride: String?,
    private val events: Events,
) {
    class Events(
        val stateChanged: () -> Unit,
        val ended: () -> Unit,
        val selectorRequested: () -> Unit,
    )

    private val form = RtmpForm(host, ::startRtmp)
    val holdsLink get() = rtmpBusy || rtmpStreaming
    fun stop() { rtmp?.stop() }

    /** Live RTMP session, if any. One at a time: it owns the camera's BLE link while it runs. */
    private var rtmp: RtmpStreamer? = null
    var rtmpBusy = false
        private set
    var rtmpStreaming = false
        private set
    var rtmpBattery = -1
        private set
    var rtmpHost = ""
        private set

    /** What the amber banner says the stream is doing: the streamer's latest step. */
    var rtmpStep = ""
        private set

    /** The camera row the current stream uses: the banner names it, and its row wears the LIVE tag. */
    var rtmpRow: CamRow? = null
        private set

    /** Swipe menu → Stream: the RTMP form. The stream takes the same BLE link a GPS-sync session holds. */
    fun onRowLivestream(r: CamRow) {
        if (!r.model.livestream) return   // the row only offers it on models that stream; belt and braces
        if (guards.sessionBlocked()) return
        if (r.device == null) {
            guards.notInRange(r)
            return
        }
        form.promptRtmp(r)
    }

    /** The stream settings the form saved; [startRtmp] reads them back. */
    private fun rtmpPref(key: String, def: String) =
        host.activity.getSharedPreferences("osmosis", Context.MODE_PRIVATE).getString(key, def).orEmpty()

    /**
     * Kick off the livestream sequence with whatever the dialog last saved. The camera leaves its own
     * AP when it joins the network, which kills every offload path — hence the teardown first, and
     * why stopping the stream is the only clean way back.
     */
    private fun startRtmp(r: CamRow, dev: BluetoothDevice) {
        val ssid = rtmpPref("rtmp_ssid", "")
        val url = rtmpPref("rtmp_url", "")
        val psk = rtmpPref("rtmp_psk", "")
        val resolutionByte = OsmoCommands.STREAM_RESOLUTIONS[rtmpPref("rtmp_res", RtmpForm.DEFAULT_STREAM_RESOLUTION)] ?: 0x0A
        val bitrateKbps = form.rtmpQualities[rtmpPref("rtmp_quality", RtmpForm.DEFAULT_STREAM_QUALITY)] ?: 6000
        val eisByte = if (r.model.djiStreamType == CameraModel.DJI_TYPE_NONE) null
            else OsmoCommands.STREAM_EIS[rtmpPref("rtmp_eis", "Off")]
        rtmpHost = url.substringAfter("//").substringBefore("/")
        rtmpRow = r
        rtmp?.stop()
        // The stream takes the camera off its AP, so the media grid behind us is dead anyway. Switch
        // first (it also does the teardown) so the user watches the BLE progress in the banner, not a
        // grid that can no longer load.
        events.selectorRequested()
        logLine("RTMP: ${r.name ?: r.mac} -> \"$ssid\", ${url.substringBefore('?')} @ ${bitrateKbps}kbps")
        val settings = RtmpStreamer.StreamSettings(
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
                DronePairing.identifier(host.activity.getSharedPreferences("osmosis", Context.MODE_PRIVATE))
            } else {
                DjiPairMessagePayload.DEFAULT_IDENTIFIER
            },
        )
        rtmpBusy = true
        rtmpStreaming = false
        rtmpBattery = -1
        rtmp = RtmpStreamer(host.activity, rtmpListenerFor(++rtmpSession))
        rtmpStep = host.activity.getString(R.string.rtmp_starting, ssid)
        events.stateChanged()
        logLine("RTMP: starting…")
        rtmp?.start(dev, settings)
    }

    /** Bumped per session so a previous streamer's late callbacks can't drive the current banner. */
    private var rtmpSession = 0

    /**
     * A fresh listener per session: [startRtmp] ends the previous streamer first, and its queued
     * `onDone` would otherwise land after the new one started and clear the banner.
     */
    private fun rtmpListenerFor(session: Int) = object : RtmpStreamer.Listener {
        private fun live() = session == rtmpSession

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

        override fun onBattery(pct: Int) {
            host.main.post {
                if (!live()) return@post
                rtmpBattery = pct
                events.stateChanged()
            }
        }

        override fun onDone(reason: String) {
            host.main.post {
                if (!live()) return@post
                rtmpBusy = false
                rtmpStreaming = false
                rtmpBattery = -1
                events.stateChanged()
                // The banner goes with the session, so say how it ended (a stop, or why it failed).
                host.toast(reason)
                // The link is released by now, so the camera is advertising again — rescan so the list
                // marks it in range and it can be tapped for media without restarting the app.
                if (host.isUiAlive) events.ended()
            }
        }
    }
}
