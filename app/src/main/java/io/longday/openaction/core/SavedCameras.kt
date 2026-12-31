package io.longday.openaction.core

import android.content.SharedPreferences
import androidx.core.content.edit
import io.longday.openaction.rsdk.CameraReadings

/**
 * Cameras the user has onboarded (paired + connected at least once). Persisted in the camera
 * prefs as a string set of "mac|name|modelId" (modelId = BLE model byte, or -1 if unknown, e.g. the
 * Pocket 3 which sends no manufacturer data). The WiFi password stays under its own "pass_<mac>" key.
 */
class SavedCameras(private val prefs: SharedPreferences) {
    data class Entry(val mac: String, val name: String, val modelId: Int)
    internal data class Clock(val at: Long, val accepted: Boolean)

    fun all(): List<Entry> =
        SavedCameraOrder.apply(
            prefs.getStringSet(KEY, emptySet()).orEmpty().mapNotNull(::parse)
                .sortedWith(compareBy({ it.name.lowercase(java.util.Locale.ROOT) }, { it.mac })),
            prefs.getString(ORDER, "").orEmpty(),
        )

    /**
     * Saved cameras ordered most-recently-connected first — drives the launcher App Shortcuts, which
     * surface the cameras the user reaches for. Never-timestamped entries (saved before this existed)
     * sort last in name order, since [all] is name-sorted and the sort below is stable.
     */
    fun recent(): List<Entry> = all().sortedByDescending { prefs.getLong(tsKey(it.mac), 0L) }

    /** Save (or refresh) a camera and stamp it as just-connected, so [recent] floats it to the top. */
    fun save(mac: String, name: String, modelId: Int?) {
        val next = prefs.getStringSet(KEY, emptySet()).orEmpty()
            .filterNot { it.substringBefore('|') == mac }
            .toMutableSet()
        next.add("$mac|$name|${modelId ?: -1}")
        prefs.edit {
            putStringSet(KEY, next)
            putLong(tsKey(mac), System.currentTimeMillis())
        }
    }

    internal fun remoteConnected(mac: String) {
        prefs.edit { putLong(remoteKey(mac), System.currentTimeMillis()) }
    }

    internal fun remoteKnown(mac: String): Boolean = prefs.contains(remoteKey(mac))

    internal fun lastConnection(mac: String, readings: Collection<CameraReadings.Reading>): Long? =
        connectionTime(prefs.getLong(remoteKey(mac), 0L), prefs.getLong(tsKey(mac), 0L), readings)

    internal fun clockAnswered(mac: String, accepted: Boolean) {
        prefs.edit { putLong(clockKey(mac, accepted), System.currentTimeMillis()) }
    }

    internal fun clock(mac: String): Clock? =
        clock(prefs.getLong(clockKey(mac, true), 0L), prefs.getLong(clockKey(mac, false), 0L))

    // Keep the advertised name intact for model detection and later alias resets.
    internal fun alias(mac: String): String? = prefs.getString("camera_alias_$mac", null)

    internal fun rename(mac: String, name: String?) {
        prefs.edit { putString("camera_alias_$mac", name?.trim()?.ifEmpty { null }) }
    }

    /** The network has a new name. Unlike [save], this is not a connection. */
    internal fun wifiRenamed(mac: String, name: String) {
        val old = all().firstOrNull { it.mac == mac } ?: return
        prefs.edit {
            putStringSet(KEY, prefs.getStringSet(KEY, emptySet()).orEmpty()
                .filterNot { it.substringBefore('|') == mac }.toSet() + "$mac|$name|${old.modelId}")
        }
    }

    internal fun move(mac: String, delta: Int): Boolean {
        val moved = SavedCameraOrder.move(all().map { it.mac }, mac, delta) ?: return false
        prefs.edit { putString(ORDER, moved.joinToString(",")) }
        return true
    }

    fun remove(mac: String) {
        val next = prefs.getStringSet(KEY, emptySet()).orEmpty()
            .filterNot { it.substringBefore('|') == mac }
            .toSet()
        val order = all().map { it.mac }.filterNot { it == mac }
        prefs.edit {
            CameraReadings.forget(this, mac)
            FileConnectionHistory.forget(this, mac)
            putStringSet(KEY, next)
            remove(tsKey(mac))
            remove(remoteKey(mac))
            remove(clockKey(mac, true))
            remove(clockKey(mac, false))
            remove("camera_alias_$mac")
            putString(ORDER, order.joinToString(","))
        }
    }

    private fun parse(s: String): Entry? {
        val p = s.split('|')
        return if (p.size >= 3) Entry(p[0], p[1], p[2].toIntOrNull() ?: -1) else null
    }

    private fun tsKey(mac: String) = "cam_ts_$mac"
    private fun remoteKey(mac: String) = "remote_ts_${mac.uppercase(java.util.Locale.ROOT)}"

    private fun clockKey(mac: String, accepted: Boolean) =
        "clock_${if (accepted) "set" else "missed"}_${mac.uppercase(java.util.Locale.ROOT)}"

    companion object {
        /** One lost answer says nothing about a clock that was right a few hours ago. */
        internal fun clock(set: Long, missed: Long): Clock? = when {
            missed - set > CLOCK_TRUST_MS -> Clock(missed, false)
            set > 0 -> Clock(set, true)
            else -> null
        }
        private const val CLOCK_TRUST_MS = 24 * 60 * 60_000L
        internal fun connectionTime(remote: Long, gallery: Long, readings: Collection<CameraReadings.Reading>): Long? {
            // Older versions dated gallery sessions only. A later reading proves that date is stale.
            if (remote == 0L && readings.any { it.at > gallery }) return null
            return maxOf(remote, gallery).takeIf { it > 0 }
        }
        private const val KEY = "saved_cameras"
        private const val ORDER = "saved_camera_order"
    }
}
