package io.longday.openaction.core

internal enum class ScanPhase { NOT_STARTED, RUNNING, COMPLETED }
enum class Availability { IN_RANGE, SEARCHING, NOT_FOUND, UNKNOWN }
internal enum class StatusIcon { IN_RANGE, OUT_OF_RANGE, NONE }
internal enum class TapOutcome { CONNECT, SEARCHING, EXPLAIN }
internal data class Tiles(val stream: Boolean, val gps: Boolean, val delete: Boolean)

internal fun availability(seen: Boolean, scan: ScanPhase): Availability = when {
    seen -> Availability.IN_RANGE
    scan == ScanPhase.RUNNING -> Availability.SEARCHING
    scan == ScanPhase.COMPLETED -> Availability.NOT_FOUND
    else -> Availability.UNKNOWN
}

internal fun cameraActions(saved: Boolean, livestreamModel: Boolean, gpsSyncModel: Boolean, availability: Availability) =
    Tiles(stream = livestreamModel && availability == Availability.IN_RANGE, gps = gpsSyncModel, delete = saved)

internal fun statusIcon(saved: Boolean, availability: Availability) = when {
    !saved || availability == Availability.IN_RANGE -> StatusIcon.IN_RANGE
    availability == Availability.NOT_FOUND -> StatusIcon.OUT_OF_RANGE
    else -> StatusIcon.NONE
}

internal fun tapOutcome(availability: Availability) = when (availability) {
    Availability.IN_RANGE -> TapOutcome.CONNECT
    Availability.SEARCHING -> TapOutcome.SEARCHING
    Availability.NOT_FOUND, Availability.UNKNOWN -> TapOutcome.EXPLAIN
}
