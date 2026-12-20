package dev.konraditurbe.osmosis.rsdk

/** A resolution belongs to this configuration, not to an FPS or an undocumented wire ID. */
internal class CaptureFormat private constructor(
    private val mode: String,
    private val resolution: String?,
    private val fps: Int?,
    private val stabilization: String?,
    private val numericId: Int?,
    private val parameter: String? = null,
) {
    private fun compatible(name: String, rate: Int?, eis: String?): Boolean =
        mode.equals(name, ignoreCase = true) && rate != null && rate == fps &&
            eis != null && eis == stabilization

    val details: String? = parameter ?: if (numericId == null) resolution else
        listOfNotNull(resolution, fps?.let { "$it fps" }, stabilization).joinToString(" · ").ifBlank { null }

    companion object {
        // Only decompose unambiguous compact camera labels; show other text verbatim.
        private val compact = Regex("""(\d+(?:\.\d+)?K|\d+p)\s*(\d{2,3})\s+(HS|RS\+?|HB|EIS Off)""")

        fun fromText(info: RsdkProtocol.ModeInfo, previous: CaptureFormat?): CaptureFormat? {
            if (info.param.isBlank()) {
                if (previous == null || !previous.mode.equals(info.name, ignoreCase = true)) return null
                if (previous.parameter == null) return previous
                return CaptureFormat(info.name, previous.resolution, previous.fps, previous.stabilization, previous.numericId)
            }
            val fields = compact.matchEntire(info.param)?.groupValues
            val fps = fields?.get(2)?.toInt()
            val stabilization = fields?.get(3)
            val id = previous?.takeIf { it.compatible(info.name, fps, stabilization) }?.numericId
            return CaptureFormat(info.name, fields?.get(1), fps, stabilization, id, info.param)
        }

        fun fromNumeric(status: RsdkProtocol.CameraStatus, previous: CaptureFormat?): CaptureFormat {
            val mode = status.modeName
            val fps = status.framesPerSecond
            val stabilization = status.stabilization
            val resolution = status.videoResolution ?: previous?.takeIf {
                it.compatible(mode, fps, stabilization) && (it.numericId == null || it.numericId == status.resolution)
            }?.resolution
            if (previous != null && previous.parameter == null && previous.mode == mode &&
                previous.numericId == status.resolution && previous.resolution == resolution &&
                previous.fps == fps && previous.stabilization == stabilization) return previous
            return CaptureFormat(mode, resolution, fps, stabilization, status.resolution)
        }
    }
}

/** Keep camera-reported parameters separate from transport acknowledgments and capture state. */
internal fun remoteTelemetry(
    numeric: RsdkProtocol.CameraStatus?, text: RsdkProtocol.ModeInfo?,
    details: String?,
): GpsSyncState.RemoteStatus {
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
