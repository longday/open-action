package dev.konraditurbe.osmosis.rsdk

/** Keep camera-reported parameters separate from transport acknowledgments and capture state. */
internal fun remoteTelemetry(
    numeric: RsdkProtocol.CameraStatus?, text: RsdkProtocol.ModeInfo?,
): GpsSyncState.RemoteStatus {
    val details = text?.param?.takeIf { it.isNotBlank() } ?: if (text == null) {
        listOfNotNull(numeric?.videoResolution, numeric?.framesPerSecond?.let { "$it fps" }, numeric?.stabilization)
            .joinToString(" · ").ifBlank { null }
    } else null
    return GpsSyncState.RemoteStatus(
        mode = text?.name?.takeIf { it.isNotBlank() } ?: numeric?.modeName,
        recording = numeric?.recording,
        cameraBattery = numeric?.battery,
        recordSeconds = numeric?.recordTimeS?.takeIf { numeric.recording == true },
        shootingDetails = details,
        sdRemainingMb = numeric?.sdRemainingMb,
        preRecording = numeric?.preRecording == true,
        remainingPhotos = numeric?.remainPhotos?.takeIf {
            numeric.photoMode && (text == null || text.name.equals(numeric.modeName, ignoreCase = true))
        },
        remainingRecordingSeconds = numeric?.remainRecordingS?.takeIf {
            !numeric.photoMode && (text == null || text.name.equals(numeric.modeName, ignoreCase = true))
        },
        cameraTemperature = numeric?.temperature,
    )
}
