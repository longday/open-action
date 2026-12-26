package io.longday.openaction.ui.main

import android.content.SharedPreferences
import androidx.core.content.edit
import io.longday.openaction.duml.OsmoCommands
import java.util.UUID

// A regular class keeps credentials out of generated toString output.
internal class StreamProfile(
    val id: String,
    val name: String,
    val url: String,
    val ssid: String,
    val password: String,
) {
    val ready = url.isNotBlank() && ssid.isNotBlank() && url.toByteArray().size <= OsmoCommands.MAX_STREAM_URL_BYTES
}

internal class StreamProfiles(private val prefs: SharedPreferences, defaultName: String) {
    // Only generated IDs use a delimiter. User-entered values live in separate strings.
    private val profiles = mutableListOf<StreamProfile>()
    val items: List<StreamProfile> get() = profiles
    val selected: StreamProfile?
        get() {
            val id = prefs.getString(SELECTED, null) ?: return null
            return profiles.firstOrNull { it.id == id }
        }

    init {
        val order = prefs.getString(ORDER, null)
        if (order == null) {
            // An explicitly empty order also records that migration has already run.
            val legacy = prefs.contains("rtmp_url") || prefs.contains("rtmp_ssid") || prefs.contains("rtmp_psk")
            if (legacy) {
                profiles.add(StreamProfile(newId(), defaultName, value("rtmp_url"), value("rtmp_ssid"), value("rtmp_psk")))
            }
            prefs.edit {
                profiles.firstOrNull()?.let { writeProfile(it) }
                writeOrder()
                remove("rtmp_url")
                remove("rtmp_ssid")
                remove("rtmp_psk")
            }
        } else if (order.isNotEmpty()) {
            for (id in order.split(',')) {
                val key = "rtmp_profile_$id"
                profiles.add(StreamProfile(id, value("${key}_name"), value("${key}_url"), value("${key}_ssid"), value("${key}_psk")))
            }
        }
    }

    fun select(id: String) {
        require(profiles.any { it.id == id })
        prefs.edit { putString(SELECTED, id) }
    }

    fun nameAvailable(name: String, exceptId: String?): Boolean {
        val trimmed = name.trim()
        return trimmed.isNotEmpty() && profiles.none { it.id != exceptId && it.name.equals(trimmed, ignoreCase = true) }
    }

    fun save(id: String?, name: String, url: String, ssid: String, password: String) {
        require(nameAvailable(name, id) && url.isNotBlank() && ssid.isNotBlank())
        val profile = StreamProfile(id ?: newId(), name.trim(), url.trim(), ssid, password)
        if (id == null) {
            profiles.add(profile)
        } else {
            val index = profiles.indexOfFirst { it.id == id }
            require(index >= 0)
            profiles[index] = profile
        }
        prefs.edit {
            writeProfile(profile)
            if (id == null) writeOrder()
        }
    }

    fun delete(id: String) {
        val index = profiles.indexOfFirst { it.id == id }
        require(index >= 0)
        profiles.removeAt(index)
        val key = "rtmp_profile_$id"
        prefs.edit {
            remove("${key}_name")
            remove("${key}_url")
            remove("${key}_ssid")
            remove("${key}_psk")
            if (prefs.getString(SELECTED, null) == id) remove(SELECTED)
            writeOrder()
        }
    }

    private fun value(key: String) = prefs.getString(key, null).orEmpty()

    private fun SharedPreferences.Editor.writeProfile(profile: StreamProfile) {
        val key = "rtmp_profile_${profile.id}"
        putString("${key}_name", profile.name)
        putString("${key}_url", profile.url)
        putString("${key}_ssid", profile.ssid)
        putString("${key}_psk", profile.password)
        putString(SELECTED, profile.id)
    }

    private fun SharedPreferences.Editor.writeOrder() {
        putString(ORDER, profiles.joinToString(",") { it.id })
    }

    private companion object {
        const val ORDER = "rtmp_profile_order"
        const val SELECTED = "rtmp_profile_selected"
        fun newId() = UUID.randomUUID().toString()
    }
}
