package io.longday.openaction.core

internal enum class ScanPhase { NOT_STARTED, RUNNING, COMPLETED }
enum class Availability { IN_RANGE, SEARCHING, NOT_FOUND, UNKNOWN }

internal fun availability(seen: Boolean, scan: ScanPhase): Availability = when {
    seen -> Availability.IN_RANGE
    scan == ScanPhase.RUNNING -> Availability.SEARCHING
    scan == ScanPhase.COMPLETED -> Availability.NOT_FOUND
    else -> Availability.UNKNOWN
}
