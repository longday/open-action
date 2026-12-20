package dev.konraditurbe.osmosis.ui.main

import android.content.Context
import android.widget.CheckBox
import android.widget.Toast
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.ble.Brand
import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.net.Action6PhotoImporter
import dev.konraditurbe.osmosis.net.HttpClient
import dev.konraditurbe.osmosis.net.summarizeAction6Import
import dev.konraditurbe.osmosis.ui.showAction6ImportSummary

internal class Action6AutoImportCoordinator(
    private val host: MainHost,
    private val http: HttpClient,
    private val session: CameraSessionInfo,
    private val transfer: TransferGate,
    private val generationCurrent: (Int) -> Boolean,
    private val resumeAfterRejoin: () -> Unit,
    autoImport: CheckBox,
) {
    init {
        val importPrefs = host.activity.getSharedPreferences("action6_auto_import", Context.MODE_PRIVATE)
        autoImport.apply {
            isChecked = importPrefs.getBoolean("enabled", false)
            setOnCheckedChangeListener { _, enabled ->
                importPrefs.edit().putBoolean("enabled", enabled).apply()
            }
        }
    }

    /** Runs for the initial manifest snapshot only; no background Wi-Fi discovery is implied. */
    fun run(files: List<CameraFile>, generation: Int) {
        val address = session.address ?: return
        if (session.modelId != 0x0018 || session.brand != Brand.DJI || transfer.running) return
        val prefs = host.activity.getSharedPreferences("action6_auto_import", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", false)) return
        val photos = files.filter { it.ext == "JPG" || it.ext == "JPEG" }
        if (photos.isEmpty()) return
        val ctx = host.activity.applicationContext
        transfer.begin()
        Thread {
            try {
                val importer = Action6PhotoImporter(ctx, http, prefs, ::logLine)
                val result = importer.run(address, photos) { generationCurrent(generation) }
                if (result.interrupted) return@Thread
                val summary = summarizeAction6Import(result)
                host.main.post {
                    if (!generationCurrent(generation) || !host.isUiAlive) return@post
                    if (summary.failed > 0) {
                        showAction6ImportSummary(host.activity, summary)
                    } else {
                        val message = host.activity.getString(
                            R.string.action6_auto_import_done, summary.saved, summary.duplicates, summary.failed,
                        )
                        // Show in this generation-checked callback; host.toast posts another callback.
                        Toast.makeText(host.activity, message, Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                logLine("Action 6 auto-import failed: ${e.javaClass.simpleName}")
            } finally {
                host.main.post {
                    transfer.end()
                    resumeAfterRejoin()
                }
            }
        }.start()
    }
}
