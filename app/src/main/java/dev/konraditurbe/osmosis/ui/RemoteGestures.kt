package dev.konraditurbe.osmosis.ui

import kotlin.math.abs

/** Deliberate, parallel motion of all participating fingers. No pinch, diagonal or tap. */
internal object RemoteGestures {
    data class Delta(val x: Float, val y: Float)
    enum class Action { START, STOP, QUICK_SWITCH }
    fun recognize(deltas: List<Delta>, minimum: Float, durationMs: Long): Action? {
        if (durationMs !in 60..1_200 || minimum <= 0 || !minimum.isFinite()) return null
        fun allAlong(axis: (Delta) -> Float, cross: (Delta) -> Float, sign: Int) =
            deltas.all { sign * axis(it) >= minimum && abs(cross(it)) <= abs(axis(it)) * .45f }
        return when (deltas.size) {
            2 -> when {
                allAlong(Delta::y, Delta::x, -1) -> Action.START
                allAlong(Delta::y, Delta::x, 1) -> Action.STOP
                else -> null
            }
            3 -> if (allAlong(Delta::x, Delta::y, -1) || allAlong(Delta::x, Delta::y, 1))
                Action.QUICK_SWITCH else null
            else -> null
        }
    }
}
