package io.longday.openaction.core

import java.util.Locale

internal object BatterySeries {
    const val INTERVAL = 10_000L
    const val RETENTION = 7 * 24 * 3_600_000L
    const val GAP = 3 * INTERVAL
    val windows = longArrayOf(60_000, 300_000, 3_600_000, 86_400_000, RETENTION)
    const val PHONE = "phone"
    fun camera(address: String) = "camera:" + address.uppercase(Locale.ROOT)
    fun storage(address: String) = "sd:" + address.uppercase(Locale.ROOT)
    fun slot(at: Long) = at / INTERVAL

    /** Null is an explicit disconnect marker, not a zero reading. */
    data class Point(val at: Long, val level: Int?)
    fun chart(rows: Sequence<Point>, end: Long, window: Long, columns: Int = 240, valid: IntRange = 0..100): List<List<Point>> {
        require(window > 0 && columns > 0)
        val start = end - window
        val span = maxOf(1, window / columns)
        val segments = mutableListOf<List<Point>>()
        var segment = mutableListOf<Point>()
        var last: Long? = null
        var bucket: Long? = null
        fun split() {
            if (segment.isNotEmpty()) segments += segment
            segment = mutableListOf()
            last = null
            bucket = null
        }
        for (row in rows) {
            if (row.at !in start..end) continue
            if (row.level == null) {
                split()
                continue
            }
            if (row.level !in valid) continue
            if (last?.let { row.at - it > GAP || row.at < it } == true) split()
            val next = (row.at - start) / span
            if (next == bucket) segment[segment.lastIndex] = row else segment += row
            bucket = next
            last = row.at
        }
        split()
        return segments
    }
}
