package dev.konraditurbe.osmosis.ui.main

import android.content.Context
import android.widget.CheckBox
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.ble.Brand
import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.net.HttpClient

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
                val importer = dev.konraditurbe.osmosis.net.Action6PhotoImporter(ctx, http, prefs)
                val result = importer.run(address, photos) { generationCurrent(generation) }
                logLine("Action 6 auto-import: ${result.saved} saved, ${result.skipped} skipped, ${result.failed} failed")
                host.main.post {
                    if (generationCurrent(generation)) {
                        host.toast(host.activity.getString(R.string.action6_auto_import_done, result.saved, result.skipped, result.failed))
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
