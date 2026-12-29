package io.longday.openaction.nas

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri

/** The owner's receive mode. App-private and never backed up, because it holds a Wi-Fi password. */
internal class ReceiveSettings(context: Context) {
    private val prefs = context.getSharedPreferences("receive_mode", Context.MODE_PRIVATE)

    // A regular class keeps the password out of generated toString output.
    class Values(
        val camera: String,
        val hotspot: Boolean,
        val ssid: String,
        val password: String,
        val limitPercent: Int,
        val process: Boolean,
        val partBytes: Long,
        val folder: Uri?,
        val deleteFromCamera: Boolean,
    ) {
        val ready get() = camera.isNotEmpty() && (hotspot || ssid.isNotBlank()) && limitPercent in 1..99 &&
            (!process || folder != null && partBytes >= MIN_PART)
    }

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) = prefs.edit { putBoolean("enabled", value) }

    var values: Values
        get() = Values(
            prefs.getString("camera", null).orEmpty(),
            prefs.getBoolean("hotspot", false),
            prefs.getString("ssid", null).orEmpty(),
            prefs.getString("password", null).orEmpty(),
            prefs.getInt("limit", 90),
            prefs.getBoolean("process", false),
            prefs.getLong("part", 4 * GB),
            prefs.getString("folder", null)?.toUri(),
            prefs.getBoolean("delete", false),
        )
        set(value) = prefs.edit {
            putString("camera", value.camera)
            putBoolean("hotspot", value.hotspot)
            putString("ssid", value.ssid)
            putString("password", value.password)
            putInt("limit", value.limitPercent)
            putBoolean("process", value.process)
            putLong("part", value.partBytes)
            putString("folder", value.folder?.toString())
            putBoolean("delete", value.deleteFromCamera)
        }

    // Another card can reuse a path and length, so only an equal digest marks a file as sent again.
    private fun key(remote: String, bytes: Long) = "received|${values.camera}|$remote|$bytes"
    fun digest(remote: String, bytes: Long): String? = prefs.getString(key(remote, bytes), null)
    fun remember(remote: String, bytes: Long, digest: String) = prefs.edit(commit = true) { putString(key(remote, bytes), digest) }

    /** Output that must be deleted if the app dies before it is finished. */
    var unfinished: Set<String>
        get() = prefs.getStringSet("unfinished", null).orEmpty()
        set(value) = prefs.edit(commit = true) { putStringSet("unfinished", value) }

    companion object {
        const val GB = 1_000_000_000L
        const val MIN_PART = GB / 10
    }
}
