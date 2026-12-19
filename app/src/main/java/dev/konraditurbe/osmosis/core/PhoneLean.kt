package dev.konraditurbe.osmosis.core

import kotlin.math.*

/** Screen-plane roll of the phone, not a vehicle inclination measurement. Positive is right. */
internal class PhoneLean {
    enum class Quality { WAITING, STALE, POOR, TRACKING }
    data class Reading(val quality: Quality, val roll: Double?, val calibrated: Boolean,
        val zeroing: Boolean, val riding: Boolean, val leftMax: Double?, val rightMax: Double?)

    private var timestamp: Long? = null
    private var filtered: Double? = null
    private var zero: Double? = null
    private var calibration = false
    private val window = ArrayDeque<Pair<Long, Double>>()
    private var riding = false
    private var left: Double? = null
    private var right: Double? = null

    fun sample(at: Long, now: Long, x: Double, y: Double, z: Double, reliable: Boolean) {
        if (at > now || now - at > FRESH_MS || timestamp?.let { at <= it } == true) return
        val prev = timestamp
        timestamp = at
        val norm = hypot(hypot(x, y), z)
        val plane = hypot(x, y)
        if (!reliable || !norm.isFinite() || norm !in 7.0..12.5 || plane < norm * 0.45) {
            filtered = null
            window.clear()
            return
        }
        val raw = Math.toDegrees(atan2(-x, y))
        val continuous = prev != null && at - prev <= MAX_GAP_MS
        if (!continuous) window.clear()
        val before = filtered
        filtered = if (before == null || prev == null || !continuous) raw
        else wrap(before + wrap(raw - before) * (1 - exp(-(at - prev) / 130.0)))
        if (calibration) {
            window.addLast(at to raw)
            while (window.size > 1 && at - window[1].first >= STABLE_MS) window.removeFirst()
            val reference = window.first().second
            val offsets = window.map { wrap(it.second - reference) }
            if (window.size >= 5 && at - window.first().first >= STABLE_MS &&
                offsets.max() - offsets.min() <= 4.0) {
                zero = wrap(reference + offsets.average())
                filtered = zero
                calibration = false
                window.clear()
                left = null
                right = null
            }
        }
        if (riding) {
            val relative = wrap(filtered!! - (zero ?: 0.0))
            if (relative <= -0.5) left = max(left ?: 0.0, -relative)
            if (relative >= 0.5) right = max(right ?: 0.0, relative)
        }
    }

    fun beginZero(now: Long) {
        if (!riding && reading(now).quality == Quality.TRACKING) {
            calibration = true
            window.clear()
        }
    }

    fun startOrResetRide(now: Long) {
        if (!calibration && reading(now).quality == Quality.TRACKING) {
            riding = true
            left = null
            right = null
        }
    }

    fun stopRide() { riding = false }

    fun suspendUpdates() {
        timestamp = null
        filtered = null
        calibration = false
        window.clear()
    }

    fun reading(now: Long): Reading {
        val at = timestamp
        val angle = filtered
        val quality = when {
            at == null -> Quality.WAITING
            now - at > FRESH_MS -> Quality.STALE
            angle == null -> Quality.POOR
            else -> Quality.TRACKING
        }
        return Reading(quality, if (quality == Quality.TRACKING && angle != null)
            wrap(angle - (zero ?: 0.0)) else null, zero != null, calibration, riding, left, right)
    }

    companion object {
        private const val FRESH_MS = 500L
        private const val MAX_GAP_MS = 200L
        private const val STABLE_MS = 650L

        private fun wrap(degrees: Double): Double = ((degrees + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
    }
}
