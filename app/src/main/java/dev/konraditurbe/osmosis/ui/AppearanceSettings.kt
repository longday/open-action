package dev.konraditurbe.osmosis.ui

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import dev.konraditurbe.osmosis.core.Appearance

internal object AppearanceSettings {
    fun read(context: Context) = Appearance.parse(
        context.getSharedPreferences("open_action", Context.MODE_PRIVATE).getString("appearance", null),
    )

    fun save(context: Context, value: Appearance) {
        context.getSharedPreferences("open_action", Context.MODE_PRIVATE).edit {
            putString("appearance", value.key)
        }
    }

    fun mode(value: Appearance) = when (value) {
        Appearance.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        Appearance.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
        Appearance.DARK -> AppCompatDelegate.MODE_NIGHT_YES
    }

    fun dark(config: Configuration) =
        config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
}
