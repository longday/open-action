package io.longday.openaction.rsdk

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.content.edit
import io.longday.openaction.core.ErrorReports
import io.longday.openaction.core.ReportEvent
import io.longday.openaction.core.ReportField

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

    fun notices(): NoticeSettings {
        val defaults = NoticeSettings()
        return NoticeSettings(prefs.getBoolean("notify", defaults.enabled), prefs.getInt("notice_every_s", defaults.intervalSeconds))
    }

    fun save(settings: NoticeSettings) = prefs.edit {
        putBoolean("notify", settings.enabled)
        putInt("notice_every_s", settings.intervalSeconds)
        // Their defaults of 60 and 10 seconds gave a watch no repeats.
        remove("notify_interval_s")
        remove("notice_interval_s")
    }
}

internal class RecordingReminders(context: Context, private val main: Handler, private val links: CameraLinks<*>,
    private val log: (String) -> Unit) :
    SharedPreferences.OnSharedPreferenceChangeListener, Runnable {
    private val store = PulsePreferences(context)
    private var settings = store.read()
    private val schedule = RecordingPulse()
    private var deadline: Long? = null
    private var closed = false
    // The next pulse does not come while the phone sleeps.
    private val awake = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenAction:recording").apply { setReferenceCounted(false) }
    private var pulses = 0
    private var lastPulse = 0L
    private var longestGap = 0L
    @Suppress("DEPRECATION")
    private val motor = (if (Build.VERSION.SDK_INT >= 31) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else context.getSystemService(Vibrator::class.java))?.takeIf { it.hasVibrator() }
    /** Android mutes notification vibration in silent mode, in Do Not Disturb and by its own setting. */
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
    private val play: (Int) -> Unit = { ms ->
        val now = SystemClock.elapsedRealtime()
        if (pulses++ == 0) log("Vibration: started, $ms ms every ${settings.intervalSeconds} s")
        else longestGap = maxOf(longestGap, now - lastPulse)
        lastPulse = now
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
        val report = links.latestRecordingMs()
        val next = schedule.update(now, report, settings, play, cancel)
        if (next != null) awake.acquire(next - now + AWAKE_MARGIN_MS)
        else ended(if (report == null) "no recording" else "last report ${now - report} ms ago")
        if (deadline == next) return
        if (deadline != null) main.removeCallbacks(this)
        deadline = next
        if (next != null) main.postDelayed(this, next - now)
    }

    private fun ended(reason: String) {
        if (awake.isHeld) awake.release()
        if (pulses == 0) return
        log("Vibration: ended ($reason) after $pulses pulses, longest gap $longestGap ms")
        ErrorReports.note(ReportEvent.VIBRATION_ENDED, ReportField.COUNT of pulses,
            ReportField.INTERVAL_S of settings.intervalSeconds, ReportField.LONGEST_GAP_MS of longestGap.toInt())
        pulses = 0
        longestGap = 0L
    }

    fun reset() {
        main.removeCallbacks(this)
        deadline = null
        schedule.update(SystemClock.elapsedRealtime(), null, settings, play, cancel)
        ended("no link")
    }

    fun close() {
        closed = true
        store.prefs.unregisterOnSharedPreferenceChangeListener(this)
        reset()
    }

    private companion object { const val AWAKE_MARGIN_MS = 5_000L }
}
