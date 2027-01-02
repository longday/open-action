package io.longday.openaction

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.google.android.material.color.DynamicColors
import io.longday.openaction.core.ErrorReports
import io.longday.openaction.rsdk.CameraWake

/**
 * Applies Material You **dynamic color** to every Activity on Android 12+ (API 31), so the app's accent,
 * surfaces and background follow the user's system/wallpaper palette. It's a no-op below API 31, where the
 * static [io.longday.openaction.R.style] theme (teal accent, cream light / neutral dark) is used instead
 * — keeping everything working back to Android 10 (minSdk 29).
 */
class OpenActionApp : Application() {
    internal lateinit var cameras: SharedPreferences
        private set
    internal lateinit var downloads: SharedPreferences
        private set

    // Commit before removing the source. On storage failure keep using the original for this process.
    private fun migratePreferences(oldName: String, name: String): SharedPreferences {
        val old = getSharedPreferences(oldName, MODE_PRIVATE)
        val current = getSharedPreferences(name, MODE_PRIVATE)
        val entries = old.all
        if (entries.isEmpty()) return current
        val editor = current.edit()
        for ((key, value) in entries) {
            if (current.contains(key)) continue
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.mapTo(mutableSetOf()) { it as String })
                else -> error("Unexpected preference type")
            }
        }
        if (!editor.commit()) return old
        deleteSharedPreferences(oldName)
        return current
    }

    override fun onCreate() {
        super.onCreate()
        cameras = migratePreferences("osmosis", "open_action_cameras")
        downloads = migratePreferences("osmosis_dl", "open_action_downloads")
        ErrorReports.startIfEnabled(this)
        CameraWake.initialize(this)
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}

internal val Context.cameraPrefs get() = (applicationContext as OpenActionApp).cameras
internal val Context.downloadPrefs get() = (applicationContext as OpenActionApp).downloads
