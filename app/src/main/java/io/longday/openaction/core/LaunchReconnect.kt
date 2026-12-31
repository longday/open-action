package io.longday.openaction.core

import android.content.Context
import androidx.core.content.edit
import java.util.Locale
import java.util.UUID

/** The launch set is opt-in, independent of the selected card or last-used camera. */
internal object LaunchReconnect {
    const val LIMIT = 2
    private const val KEY = "remote_launch_addresses"
    private const val OPENED = "remote_opened_address"
    val processMarker: String = UUID.randomUUID().toString()
    private val addressPattern = Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")

    fun address(raw: String) = raw.uppercase(Locale.ROOT).takeIf(addressPattern::matches)

    fun targets(savedOrder: List<String>, enabled: Set<String>): List<String> {
        val allowed = enabled.mapNotNull(::address).toSet()
        return savedOrder.mapNotNull(::address).distinct().filter { it in allowed }.take(LIMIT)
    }

    fun toggled(enabled: Set<String>, raw: String): Set<String>? {
        val id = address(raw) ?: return null
        val normalized = enabled.mapNotNull(::address).toSet()
        return when {
            id in normalized -> normalized - id
            normalized.size < LIMIT -> normalized + id
            else -> null
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("open_action", Context.MODE_PRIVATE)
    fun enabled(context: Context): Set<String> = prefs(context).getStringSet(KEY, null).orEmpty().toSet()

    /** The camera whose Remote opens when the app starts. */
    fun opened(context: Context): String? = prefs(context).getString(OPENED, null)
    fun open(context: Context, address: String?) = prefs(context).edit { putString(OPENED, address) }

    fun toggle(context: Context, raw: String): Boolean {
        val next = toggled(enabled(context), raw) ?: return false
        prefs(context).edit { putStringSet(KEY, next) }
        address(raw)?.let {
            presence.clear(it)
            if (it !in next) recovery.clear(it)
        }
        return true
    }

    fun disable(context: Context, addresses: Collection<String>) {
        val remove = addresses.mapNotNull(::address).toSet()
        val old = enabled(context)
        val next = old.filterNot { address(it) in remove }.toSet()
        if (old != next) prefs(context).edit { putStringSet(KEY, next) }
        if (opened(context) in remove) open(context, null)
        remove.forEach {
            recovery.clear(it)
            presence.clear(it)
        }
    }

    // Main-thread state survives activity recreation, not process death.
    val recovery = Recovery()
    val presence = Presence()

    /** Switched off, not disconnected by the user: reconnect once it answers again. */
    fun switchedOff(address: String) {
        recovery.clear(address)
        presence.sleep(address)
    }

    fun disconnected(address: String) {
        recovery.clear(address)
        presence.hold(address)
    }

    class Presence {
        private val misses = mutableMapOf<String, Int>()
        private val asleep = mutableSetOf<String>()
        private val resting = mutableSetOf<String>()

        fun hold(address: String) {
            asleep.remove(address)
            misses[address] = 0
        }

        /** Advertisements do not tell whether this camera is on, so it is held until it answers a probe. */
        fun sleep(address: String) {
            misses[address] = 0
            asleep.add(address)
        }

        /** The user sent it to sleep: checks in the background could wake it. */
        fun rest(address: String) { resting.add(address) }

        fun clear(address: String) {
            misses.remove(address)
            asleep.remove(address)
            resting.remove(address)
        }

        /** Whether to look for it without a screen: not after the user disconnected it or sent it to sleep. */
        fun searchable(address: String) = address !in resting && (address !in misses || address in asleep)

        fun toProbe(targets: List<String>, seen: Set<String>): String? =
            targets.firstOrNull { it in asleep && it in seen }
        fun allowed(address: String) = address !in misses

        fun eligible(saved: List<String>, enabled: Set<String>, seen: Set<String>? = null): List<String> {
            val targets = targets(saved, enabled)
            return if (seen == null) targets.filter(::allowed) else complete(targets, seen)
        }

        fun interrupt() { misses.keys.forEach { misses[it] = 0 } }

        // Don't end a group scan on the first camera, or count a partial window as absence.
        fun ready(targets: Set<String>, seen: Set<String>) =
            seen.containsAll(targets) && seen.any(::allowed)

        fun complete(targets: List<String>, seen: Set<String>): List<String> {
            for (address in targets) {
                val previous = misses[address] ?: continue
                val count = if (address in seen) 0 else previous + 1
                if (count >= 3) clear(address) else misses[address] = count
            }
            return targets.filter { it in seen && allowed(it) }
        }
    }

    class Recovery {
        class Attempt(val address: String) {
            internal var retryAtMs: Long? = null
        }

        private val attempts = mutableMapOf<String, Attempt>()

        fun begin(address: String, automatic: Boolean): Attempt? {
            clear(address)
            if (!automatic) return null
            return Attempt(address).also { attempts[address] = it }
        }

        fun clear(address: String) { attempts.remove(address) }

        fun failed(address: String): Boolean = attempts[address]?.retryAtMs != null

        fun fail(attempt: Attempt, nowMs: Long = System.nanoTime() / 1_000_000L) {
            if (attempts[attempt.address] === attempt) attempt.retryAtMs = nowMs + 5_000L
        }

        fun watchDelayMs(targets: Set<String>, nowMs: Long = System.nanoTime() / 1_000_000L): Long =
            targets.maxOfOrNull { address ->
                attempts[address]?.retryAtMs?.let { (it - nowMs).coerceAtLeast(0L) } ?: 0L
            } ?: 0L
    }

    /** Rotation or transient foreground changes cannot launch another connection attempt. */
    class Once(consumed: Boolean = false) {
        var consumed = consumed
            private set
        fun consume(): Boolean {
            if (consumed) return false
            consumed = true
            return true
        }
    }
}
