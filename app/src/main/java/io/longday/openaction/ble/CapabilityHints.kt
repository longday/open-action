package io.longday.openaction.ble

object CapabilityHints {
    private val gpsModels = buildList {
        for (model in CameraModel.known) if (model.gpsSync) add(model.name)
    }

    fun gpsModelNames(): List<String> = gpsModels
}
