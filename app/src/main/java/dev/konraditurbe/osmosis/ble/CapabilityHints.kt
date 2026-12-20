package dev.konraditurbe.osmosis.ble

enum class Limit { LIVESTREAM, GPS_SYNC }

object CapabilityHints {
    private val gpsModels = buildList {
        for (model in CameraModel.known) if (model.gpsSync) add(model.name)
    }

    fun gpsModelNames(): List<String> = gpsModels

    fun unavailable(model: CameraModel): Set<Limit> = buildSet {
        if (!model.livestream) add(Limit.LIVESTREAM)
        if (!model.gpsSync) add(Limit.GPS_SYNC)
    }
}
