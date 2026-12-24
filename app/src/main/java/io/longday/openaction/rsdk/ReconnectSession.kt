package io.longday.openaction.rsdk

import io.longday.openaction.ble.GattSetup
import io.longday.openaction.core.LaunchReconnect

/** Policy only; the service owns the radio, clock and cancellation of scheduled work. */
internal class ReconnectSession {
    data class Retry(val token: Long, val delayMs: Long)
    private enum class Phase { STOPPED, CONNECTING, ACTIVE, WAITING }
    private var phase = Phase.STOPPED
    private var token = 0L
    private var allowRetries = false
    private var connectedAtMs = 0L
    private var retries = 0

    // Initial setup (including launcher requests) owns its single retry in GattSetup.
    fun begin(): Long {
        phase = Phase.CONNECTING
        allowRetries = false
        retries = 0
        return ++token
    }

    fun isCurrent(t: Long) = t == token && (phase == Phase.CONNECTING || phase == Phase.ACTIVE)

    fun connected(t: Long, nowMs: Long): Boolean {
        if (t != token || phase != Phase.CONNECTING) return false
        allowRetries = true
        connectedAtMs = nowMs
        phase = Phase.ACTIVE
        return true
    }

    /** Do not reopen the approval prompt from either a pending retry or the next advertisement. */
    fun approvalFailed(t: Long, address: String, presence: LaunchReconnect.Presence) {
        if (!isCurrent(t)) return
        stop()
        presence.hold(address)
    }

    fun lost(t: Long, nowMs: Long, reason: String? = null): Retry? {
        if (!isCurrent(t)) return null
        if (phase == Phase.ACTIVE && nowMs - connectedAtMs >= STABLE_MS) retries = 0
        if (!allowRetries || retries == BACKOFF.size || reason == GattSetup.MTU_TIMEOUT) {
            stop()
            return null
        }
        phase = Phase.WAITING
        return Retry(++token, BACKOFF[retries++])
    }

    fun beginRetry(t: Long): Boolean {
        if (t != token || phase != Phase.WAITING) return false
        phase = Phase.CONNECTING
        return true
    }

    fun stop() {
        ++token
        phase = Phase.STOPPED
        allowRetries = false
        retries = 0
    }

    private companion object {
        val BACKOFF = longArrayOf(1_000L, 3_000L, 6_000L)
        const val STABLE_MS = 20_000L
    }
}
