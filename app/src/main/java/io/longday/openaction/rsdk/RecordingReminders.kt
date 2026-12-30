package io.longday.openaction.rsdk

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.content.edit

internal class PulsePreferences(context: Context) {
    val prefs = context.getSharedPreferences("recording_pulses", Context.MODE_PRIVATE)

    fun read(): PulseSettings {
        val defaults = PulseSettings()
        return PulseSettings(prefs.getBoolean("enabled", defaults.enabled),
            prefs.getInt("duration_ms", defaults.durationMs), prefs.getInt("interval_s", defaults.intervalSeconds))
    }

    fun save(settings: PulseSettings) = prefs.edit {
        putBoolean("enabled", settings.enabled)
        putInt("duration_ms", settings.durationMs)
        putInt("interval_s", settings.intervalSeconds)
    }
}

internal class RecordingReminders(context: Context, private val main: Handler, private val links: CameraLinks<*>) :
    SharedPreferences.OnSharedPreferenceChangeListener, Runnable {
    private val store = PulsePreferences(context)
    private var settings = store.read()
    private val schedule = RecordingPulse()
    private var deadline: Long? = null
    private var closed = false
    @Suppress("DEPRECATION")
    private val motor = (if (Build.VERSION.SDK_INT >= 31) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else context.getSystemService(Vibrator::class.java))?.takeIf { it.hasVibrator() }
    /** Phones mute notification vibration in silent mode and by their own settings. The owner asked for this one. */
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
    private val play: (Int) -> Unit = { ms ->
        motor?.vibrate(VibrationEffect.createOneShot(ms.toLong(), VibrationEffect.DEFAULT_AMPLITUDE), attributes)
    }
    private val cancel: () -> Unit = { motor?.cancel() }

    init { store.prefs.registerOnSharedPreferenceChangeListener(this) }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
        settings = store.read()
        refresh()
    }

    override fun run() {
        deadline = null
        refresh()
    }

    fun refresh() {
        if (closed || motor == null) return
        val now = SystemClock.elapsedRealtime()
        val next = schedule.update(now, links.latestRecordingMs(), settings, play, cancel)
        if (deadline == next) return
        if (deadline != null) main.removeCallbacks(this)
        deadline = next
        if (next != null) main.postDelayed(this, next - now)
    }

    fun reset() {
        main.removeCallbacks(this)
        deadline = null
        schedule.update(SystemClock.elapsedRealtime(), null, settings, play, cancel)
    }

    fun close() {
        closed = true
        store.prefs.unregisterOnSharedPreferenceChangeListener(this)
        reset()
    }
}
