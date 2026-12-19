package dev.konraditurbe.osmosis.rsdk

/** Target GPS packet cadence, not a guarantee of new fixes or camera telemetry rate. */
internal enum class GpsCadence(val hertz: Int) {
    OFF(0), ONE(1), FIVE(5), TEN(10);

    val intervalMs: Long? get() = if (hertz == 0) null else 1_000L / hertz

    companion object {
        fun fromStored(hertz: Int) = entries.firstOrNull { it.hertz == hertz } ?: ONE
    }
}
