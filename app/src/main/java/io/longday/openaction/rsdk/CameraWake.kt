package io.longday.openaction.rsdk

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import java.util.Locale

/** DJI 001A companion advertisement. This is a wake attempt, not camera confirmation. */
internal object CameraWake {
    const val MANUFACTURER_ID = 0x4B57
    const val BROADCAST_MS = 2000
    private val addressPattern = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")

    private fun key(address: String): String? =
        address.uppercase(Locale.ROOT).takeIf(addressPattern::matches)

    fun manufacturerPayload(address: String): ByteArray? {
        val octets = (key(address) ?: return null).split(':').map { it.toInt(16).toByte() }
        if (octets.all { it == 0.toByte() } || octets.all { it == 0xff.toByte() }) return null
        return byteArrayOf('P'.code.toByte(), *octets.asReversed().toByteArray())
    }

    /** Elapsed timestamps survive an app restart, but never a phone reboot. */
    class RecentSleep(private val save: (Map<String, Long>) -> Unit = {}) {
        private val queued = LinkedHashMap<String, Long>()

        @Synchronized fun restore(entries: Map<String, *>, boot: Int, now: Long) {
            queued.clear()
            if (boot >= 0 && entries["boot"] == boot) {
                entries.entries.sortedBy { it.value as? Long ?: -1L }.forEach { (address, at) ->
                    if (at is Long && at >= 0 && now - at in 0L..MAX_MS && manufacturerPayload(address) != null) {
                        remember(address, at)
                    }
                }
            }
            if (entries.isNotEmpty()) save(queued)
        }
        @Synchronized fun mark(address: String, model: Int?, at: Long) {
            if (model !in setOf(0xFF33, 0xFF44, 0xFF55) || manufacturerPayload(address) == null) return
            remember(address, at)
            save(queued)
        }

        private fun remember(address: String, at: Long) {
            val addressKey = key(address) ?: return
            queued.entries.removeAll { at - it.value !in 0L..MAX_MS }
            queued.remove(addressKey)
            if (queued.size >= 16) queued.remove(queued.keys.first())
            queued[addressKey] = at
        }

        @Synchronized fun ready(address: String, now: Long): Boolean =
            queued[key(address)]?.let { now - it in SleepIntent.SETTLE_MS..MAX_MS } == true

        @Synchronized fun nextChange(address: String, now: Long): Long? {
            val at = queued[key(address)] ?: return null
            return when (now - at) {
                in 0L until SleepIntent.SETTLE_MS -> at + SleepIntent.SETTLE_MS
                in SleepIntent.SETTLE_MS..MAX_MS -> at + MAX_MS + 1
                else -> null
            }
        }
        @Synchronized fun clear(address: String) {
            if (queued.remove(key(address)) != null) save(queued)
        }

        companion object {
            // Conservative 29-minute limit below DJI's documented <=30 minutes asleep.
            private const val MAX_MS = 29 * 60_000L
        }
    }

    var recentSleep = RecentSleep()
        private set

    fun initialize(context: Context) {
        val boot = Settings.Global.getInt(context.contentResolver,
            Settings.Global.BOOT_COUNT, -1)
        val prefs = context.getSharedPreferences("camera_sleep", Context.MODE_PRIVATE)
        recentSleep = RecentSleep { queued ->
            prefs.edit {
                clear()
                if (boot >= 0 && queued.isNotEmpty()) {
                    putInt("boot", boot)
                    queued.forEach { (address, at) -> putLong(address, at) }
                }
            }
        }.apply { restore(prefs.all, boot, SystemClock.elapsedRealtime()) }
    }
}
