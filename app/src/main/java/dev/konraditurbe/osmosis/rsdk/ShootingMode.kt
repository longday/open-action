package dev.konraditurbe.osmosis.rsdk

/** Mode IDs from DJI 1D02, referenced explicitly by the 1D04 direct switch contract. */
internal enum class ShootingMode(val wireId: Int) {
    VIDEO(0x01), PHOTO(0x05), SLOW_MOTION(0x00), TIMELAPSE(0x02), HYPERLAPSE(0x0A), SUPERNIGHT(0x28),
    PANORAMIC_VIDEO(0x38), PANORAMIC_HYPERLAPSE(0x3A), SELFIE(0x3C), PANORAMIC_PHOTO(0x3F),
    BOOST_VIDEO(0x41), VORTEX(0x43), PANORAMIC_SUPERNIGHT(0x44), SINGLE_LENS_SUPERNIGHT(0x4A);

    companion object {
        private val base = listOf(VIDEO, PHOTO, SLOW_MOTION, TIMELAPSE, HYPERLAPSE)
        fun choices(model: Int?): List<ShootingMode> = when (model) {
            0xFF33 -> base                                    // Action 4 has no SuperNight.
            0xFF44, 0xFF55 -> base + SUPERNIGHT                // 5 Pro and 6.
            0xFF66 -> listOf(PANORAMIC_VIDEO, PANORAMIC_PHOTO, PANORAMIC_HYPERLAPSE, SELFIE,
                BOOST_VIDEO, VORTEX, PANORAMIC_SUPERNIGHT, SINGLE_LENS_SUPERNIGHT)
            else -> emptyList()
        }

        /** Text-only, stale, busy or streaming cameras cannot be assumed idle. */
        fun canSwitch(status: RsdkProtocol.CameraStatus?, receivedAtMs: Long?, nowMs: Long): Boolean =
            status != null && receivedAtMs != null && nowMs - receivedAtMs in 0L..4_000L &&
                status.status in 0..2 && status.mode != 0x1A && status.mode != 0x23

        /** Only a fresh numeric observation confirms the current mode, never the command reply. */
        fun observed(status: RsdkProtocol.CameraStatus?): ShootingMode? =
            entries.firstOrNull { it.wireId == status?.mode }
    }
}

internal data class RemoteCameraTarget(val address: String, val name: String, val modelId: Int?)
