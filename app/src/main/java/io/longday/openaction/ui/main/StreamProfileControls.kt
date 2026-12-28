package io.longday.openaction.ui.main

import android.content.Context
import android.content.res.ColorStateList
import android.net.wifi.WifiManager
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import io.longday.openaction.R
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.duml.OsmoCommands

/** Null without Wi-Fi, location access or a readable name. */
@Suppress("DEPRECATION")
internal fun Context.currentSsid(): String? = try {
    getSystemService(WifiManager::class.java)?.connectionInfo?.ssid
        ?.removeSurrounding("\"")?.takeIf { it != "<unknown ssid>" }
} catch (_: SecurityException) { null }

internal class StreamProfileControls(
    settings: View,
    private val profiles: StreamProfiles,
    colors: DashboardPalette,
    private val changed: () -> Unit,
) {
    private val context = settings.context
    private val picker = settings.requireViewById<MaterialButton>(R.id.streamProfile)
    private val edit = settings.requireViewById<MaterialButton>(R.id.streamProfileEdit)
    private val delete = settings.requireViewById<ImageButton>(R.id.streamProfileDelete)

    init {
        picker.backgroundTintList = ColorStateList.valueOf(colors.selected)
        picker.setTextColor(colors.blue)
        picker.iconTint = ColorStateList.valueOf(colors.blue)
        picker.setOnClickListener { choose() }
        settings.requireViewById<MaterialButton>(R.id.streamProfileNew).apply {
            setTextColor(colors.blue)
            setOnClickListener { editor(null) }
        }
        edit.setTextColor(colors.blue)
        edit.setOnClickListener { profiles.selected?.let(::editor) }
        delete.imageTintList = ColorStateList.valueOf(colors.warning)
        delete.setOnClickListener { profiles.selected?.let(::confirmDelete) }
        render()
    }

    private fun render() {
        val current = profiles.selected
        picker.isVisible = profiles.items.isNotEmpty()
        picker.text = current?.name ?: context.getString(R.string.stream_profile_choose)
        edit.isVisible = current != null
        delete.isVisible = current != null
    }

    private fun refresh() {
        render()
        changed()
    }

    private fun choose() {
        val items = profiles.items
        val selected = profiles.selected?.id
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.stream_profile_choose)
            .setSingleChoiceItems(items.map { it.name }.toTypedArray(), items.indexOfFirst { it.id == selected }) { dialog, i ->
                profiles.select(items[i].id)
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(profile: StreamProfile) {
        MaterialAlertDialogBuilder(context)
            .setMessage(context.getString(R.string.stream_profile_delete, profile.name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                profiles.delete(profile.id)
                refresh()
            }.show()
    }

    private fun editor(profile: StreamProfile?) {
        val form = LayoutInflater.from(context).inflate(R.layout.stream_profile_editor, null)
        val name = form.requireViewById<TextInputLayout>(R.id.rtmpNameInput)
        val url = form.requireViewById<TextInputLayout>(R.id.rtmpUrlInput)
        val network = form.requireViewById<TextInputLayout>(R.id.rtmpSsidInput)
        val password = form.requireViewById<EditText>(R.id.rtmpPsk)
        fun TextInputLayout.fill(value: String?) {
            val field = checkNotNull(editText)
            field.setText(value)
            field.doAfterTextChanged { error = null }
        }
        name.fill(profile?.name)
        url.fill(profile?.url)
        network.fill(profile?.ssid ?: context.currentSsid().orEmpty())
        password.setText(profile?.password)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(if (profile == null) R.string.stream_profile_new else R.string.stream_profile_edit)
            .setView(form)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val label = name.editText!!.text.toString().trim()
            val destination = url.editText!!.text.toString().trim()
            val ssid = network.editText!!.text.toString()
            name.error = when {
                label.isBlank() -> context.getString(R.string.stream_profile_required)
                !profiles.nameAvailable(label, profile?.id) -> context.getString(R.string.stream_profile_duplicate)
                else -> null
            }
            url.error = when {
                destination.isBlank() -> context.getString(R.string.rtmp_need_url)
                destination.toByteArray().size > OsmoCommands.MAX_STREAM_URL_BYTES ->
                    context.getString(R.string.stream_profile_limit, OsmoCommands.MAX_STREAM_URL_BYTES)
                else -> null
            }
            network.error = if (ssid.isBlank()) context.getString(R.string.rtmp_need_ssid) else null
            val invalid = listOf(name, url, network).firstOrNull { it.error != null }
            if (invalid != null) {
                invalid.editText?.requestFocus()
                return@setOnClickListener
            }
            profiles.save(profile?.id, label, destination, ssid, password.text.toString())
            dialog.dismiss()
            refresh()
        }
    }
}
