package io.longday.openaction.core

internal object ConnectionSeries {
    enum class State { ACTIVE, CLOSED, INTERRUPTED }

    data class Interval(val start: Long, val end: Long, val state: State) {
        fun overlap(from: Long, until: Long) = (minOf(end, until) - maxOf(start, from)).coerceAtLeast(0)
    }

    // Only sessions started in this process can still be live. A checkpoint from an
    // earlier process is a lower bound, not an invitation to extrapolate until now.
    class Sessions {
        private data class Start(val wall: Long, val elapsed: Long)
        private val active = mutableMapOf<String, Start>()

        fun begin(source: String, wall: Long, elapsed: Long) {
            active[source] = Start(wall, elapsed)
        }

        fun sample(source: String, elapsed: Long, closing: Boolean = false): Interval? {
            val start = (if (closing) active.remove(source) else active[source]) ?: return null
            val duration = (elapsed - start.elapsed).coerceAtLeast(0)
            return Interval(start.wall, start.wall + duration, if (closing) State.CLOSED else State.ACTIVE)
        }
    }
}
