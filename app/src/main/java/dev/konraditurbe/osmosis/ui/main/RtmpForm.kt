package dev.konraditurbe.osmosis.ui.main

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.net.wifi.WifiManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.ble.CameraModel
import dev.konraditurbe.osmosis.duml.OsmoCommands
import dev.konraditurbe.osmosis.ui.CamRow

internal class RtmpForm(
    private val host: MainHost,
    private val startRtmp: (CamRow, BluetoothDevice) -> Unit,
) {
    /**
     * Mimo's "Streaming Quality" is a bitrate preset — djictl exposes no quality enum, and these are
     * the DJI app's own ballpark values.
     */
    val rtmpQualities = linkedMapOf(
        "Smooth — 2500 kbps" to 2500,
        "HD — 4000 kbps" to 4000,
        "High — 6000 kbps" to 6000,
        "Max — 10000 kbps" to 10000,
    )

    /** The phone's current SSID, to save typing. Blank when we can't read it (no location permission). */
    @Suppress("DEPRECATION") // connectionInfo still answers on every API we ship to; the replacement
    private fun currentSsid(): String = try { // needs a NetworkCallback we have no use for here.
        host.activity.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid
            ?.removeSurrounding("\"")?.takeIf { it != "<unknown ssid>" }.orEmpty()
    } catch (_: SecurityException) {
        ""
    }

    /**
     * The RTMP form: network, URL, resolution, bitrate and stabilization. The camera joins our home
     * network here, so this must not run while an offload session is live — [startRtmp] tears it down.
     *
     * The form only *edits* the saved settings; everything it writes goes to prefs and [startRtmp]
     * reads them back, so the next stream opens on the same settings. Once started, the lockout banner
     * carries the progress and the stop control, as it does for GPS sync.
     */
    fun promptRtmp(r: CamRow) {
        // Non-null by construction: the swipe menu only offers this for a row with a live device.
        val dev = r.device ?: return
        val prefs = host.activity.getSharedPreferences("osmosis", Context.MODE_PRIVATE)
        val view = host.activity.layoutInflater.inflate(R.layout.dialog_rtmp, null)
        val url = view.findViewById<EditText>(R.id.rtmpUrl)
        val ssid = view.findViewById<EditText>(R.id.rtmpSsid)
        val psk = view.findViewById<EditText>(R.id.rtmpPsk)
        val resSpin = view.findViewById<Spinner>(R.id.rtmpResolution)
        val qualSpin = view.findViewById<Spinner>(R.id.rtmpQuality)
        val eisSpin = view.findViewById<Spinner>(R.id.rtmpEis)

        url.setText(prefs.getString("rtmp_url", ""))
        ssid.setText(prefs.getString("rtmp_ssid", currentSsid()))
        psk.setText(prefs.getString("rtmp_psk", ""))

        // Resolution / quality / EIS labels come from the protocol tables, so the dialog can't drift
        // from the bytes on the wire.
        val resolutions = OsmoCommands.STREAM_RESOLUTIONS.keys.toList()
        val qualities = rtmpQualities.keys.toList()
        resSpin.adapter = ArrayAdapter(host.activity, android.R.layout.simple_spinner_dropdown_item, resolutions)
        qualSpin.adapter = ArrayAdapter(host.activity, android.R.layout.simple_spinner_dropdown_item, qualities)
        val savedRes = prefs.getString("rtmp_res", DEFAULT_STREAM_RESOLUTION)
        val savedQuality = prefs.getString("rtmp_quality", DEFAULT_STREAM_QUALITY)
        resSpin.setSelection(resolutions.indexOf(savedRes).coerceAtLeast(0))
        qualSpin.setSelection(qualities.indexOf(savedQuality).coerceAtLeast(0))

        // djictl only sends SetImageStabilization to an Action 4 / Action 5 Pro; on every other model
        // the camera keeps its own setting, so the picker is inert rather than missing.
        val eisChoices = OsmoCommands.STREAM_EIS.keys.toList()
        eisSpin.adapter = ArrayAdapter(host.activity, android.R.layout.simple_spinner_dropdown_item, eisChoices)
        eisSpin.setSelection(eisChoices.indexOf(prefs.getString("rtmp_eis", "Off")).coerceAtLeast(0))
        if (r.model.djiStreamType == CameraModel.DJI_TYPE_NONE) {
            eisSpin.isEnabled = false
            view.findViewById<TextView>(R.id.rtmpEisLabel).text = host.activity.getString(R.string.rtmp_eis_unsupported)
        }

        val dlg = AlertDialog.Builder(host.activity)
            .setTitle(host.activity.getString(R.string.rtmp_title, r.name ?: r.mac))
            .setView(view)
            .setPositiveButton(R.string.rtmp_start_button, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        // Validate before letting the dialog close: an empty URL or SSID keeps the form up.
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val u = url.text.toString().trim()
                val s = ssid.text.toString().trim()
                when {
                    u.isEmpty() -> host.toast(host.activity.getString(R.string.rtmp_need_url))
                    s.isEmpty() -> host.toast(host.activity.getString(R.string.rtmp_need_ssid))
                    else -> {
                        prefs.edit {
                            putString("rtmp_url", u)
                            putString("rtmp_ssid", s)
                            putString("rtmp_psk", psk.text.toString())
                            putString("rtmp_res", resSpin.selectedItem.toString())
                            putString("rtmp_quality", qualSpin.selectedItem.toString())
                            putString("rtmp_eis", eisSpin.selectedItem.toString())
                        }
                        // From here the banner shows the progress, so the form gets out of the way.
                        dlg.dismiss()
                        startRtmp(r, dev)
                    }
                }
            }
        }
        dlg.show()
    }

    companion object {
        /** Preset labels double as the stored pref values, so the dialog and the bar's restart path
         *  must read the same one — renaming a preset here would reset everyone's saved stream. */
        const val DEFAULT_STREAM_RESOLUTION = "1080p"
        const val DEFAULT_STREAM_QUALITY = "High — 6000 kbps"
    }
}
