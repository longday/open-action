package io.longday.openaction.core

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** Round positions for the grid of a history chart. */
internal object ChartAxis {
    private val steps = longArrayOf(15_000, 60_000, 900_000, 6 * 3_600_000, 24 * 3_600_000)

    fun step(window: Long): Long = steps.firstOrNull { window / it <= 5 } ?: steps.last()

    /** [offset] is the local time zone's, so that days start at local midnight. */
    fun times(start: Long, end: Long, step: Long, offset: Long): List<Long> {
        val first = Math.ceilDiv(start + offset, step) * step - offset
        return (first..end step step).toList()
    }

    /** Covers [min]..[max] with at most four equal steps of 1, 2 or 5 times a power of ten. */
    fun values(min: Double, max: Double): List<Double> {
        // A change below a tenth would fill the whole height and look like a large one.
        val raw = maxOf((max - min) / 3, 0.1)
        val power = 10.0.pow(floor(log10(raw) + 1e-9))
        val step = listOf(1, 2, 5, 10).map { it * power }.first { it >= raw * (1 - 1e-9) }
        val low = floor(min / step + 1e-9)
        val high = maxOf(ceil(max / step - 1e-9), low + 1)
        return generateSequence(low) { it + 1 }.takeWhile { it <= high }.map { it * step }.toList()
    }
}
