package dev.konraditurbe.osmosis.ui.main

import android.view.View
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.core.Appearance
import dev.konraditurbe.osmosis.ui.AppearanceSettings

internal class AppearanceController(
    private val host: MainHost,
    private val busy: () -> BusySnapshot,
) {
    private val appearance = AppearanceSettings.read(host.activity)
    private var appearanceDark = false
    private var appearanceReopening = false
    val reopening get() = appearanceReopening

    fun beforeCreate() {
        host.activity.delegate.localNightMode = AppearanceSettings.mode(appearance)
    }

    fun afterCreate() {
        appearanceDark = AppearanceSettings.dark(host.activity.resources.configuration)
    }

    fun updateMainSystemBars(root: View, color: Int?) {
        val surface = color ?: host.activity.getColor(R.color.osmo_bg)
        root.setBackgroundColor(surface)
        val style = if (appearanceDark) SystemBarStyle.dark(surface)
            else SystemBarStyle.light(surface, 0xff1a1e27.toInt())
        host.activity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }

    fun updateIfIdle(): Boolean {
        val chosen = AppearanceSettings.read(host.activity)
        val currentlySystemDark = AppearanceSettings.dark(host.activity.application.resources.configuration)
        if (chosen == appearance && chosen.dark(currentlySystemDark) == appearanceDark) return true
        if (busy().blocksAppearanceRecreate()) return false
        appearanceReopening = true
        host.activity.recreate()
        return true
    }

    fun showOptions() {
        val choices = Appearance.entries
        val labels = listOf(R.string.appearance_system, R.string.appearance_light, R.string.appearance_dark)
            .map(host.activity::getString).toTypedArray()
        AlertDialog.Builder(host.activity).setTitle(R.string.appearance_title)
            .setSingleChoiceItems(labels, choices.indexOf(AppearanceSettings.read(host.activity))) { dialog, index ->
                dialog.dismiss()
                AppearanceSettings.save(host.activity, choices[index])
                if (!updateIfIdle()) host.toast(host.activity.getString(R.string.appearance_pending))
            }.setNegativeButton(R.string.cancel, null).show()
    }
}
