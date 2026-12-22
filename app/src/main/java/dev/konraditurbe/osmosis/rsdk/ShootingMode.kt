package dev.konraditurbe.osmosis.rsdk

internal enum class SwitchAvailability {
    AVAILABLE, NO_LINK, SLEEPING, MODEL_UNSUPPORTED, NO_FRESH_STATUS, BUSY
}

internal data class ModeSwitchState(
    val availability: SwitchAvailability,
    val choices: List<ShootingMode> = emptyList(),
    val refreshAtMs: Long? = null,
) {
    companion object {
        val noLink = ModeSwitchState(SwitchAvailability.NO_LINK)
    }
}

/** Mode IDs from DJI 1D02, referenced explicitly by the 1D04 direct switch contract. */
internal enum class ShootingMode(val wireId: Int) {
    VIDEO(0x01), PHOTO(0x05), SLOW_MOTION(0x00), TIMELAPSE(0x02), HYPERLAPSE(0x0A), SUPERNIGHT(0x28),
    PANORAMIC_VIDEO(0x38), PANORAMIC_HYPERLAPSE(0x3A), SELFIE(0x3C), PANORAMIC_PHOTO(0x3F),
    BOOST_VIDEO(0x41), VORTEX(0x43), PANORAMIC_SUPERNIGHT(0x44), SINGLE_LENS_SUPERNIGHT(0x4A);

    companion object {
        private val base = listOf(VIDEO, PHOTO, SLOW_MOTION, TIMELAPSE, HYPERLAPSE)
        private val withSuperNight = base + SUPERNIGHT
        private val panoramic = listOf(PANORAMIC_VIDEO, PANORAMIC_PHOTO, PANORAMIC_HYPERLAPSE, SELFIE,
            BOOST_VIDEO, VORTEX, PANORAMIC_SUPERNIGHT, SINGLE_LENS_SUPERNIGHT)

        fun choices(model: Int?): List<ShootingMode> = when (model) {
            0xFF33 -> base                                    // Action 4 has no SuperNight.
            0xFF44, 0xFF55 -> withSuperNight                  // 5 Pro and 6.
            0xFF66 -> panoramic
            else -> emptyList()
        }

        // Action 6 can accept a virtual QS key without changing its capture mode.
        fun quickTarget(model: Int?, status: RsdkProtocol.CameraStatus?): ShootingMode? =
            if (model != 0xFF55) null else when (observed(status)) {
                VIDEO -> PHOTO
                PHOTO -> VIDEO
                else -> null
            }

        private const val FRESH_MS = 4_000L

        fun switchState(
            link: CameraLinks.Link<*>?, sleep: SleepIntent?, model: Int?, nowMs: Long,
        ): ModeSwitchState {
            if (link == null || !link.connected) return ModeSwitchState.noLink
            val sleepUntil = sleep?.expiresAt(link.key)
            val state = availability(true, sleepUntil != null && nowMs < sleepUntil, model,
                link.numeric, link.numericAtMs, nowMs)
            val refreshAt = when (state) {
                SwitchAvailability.SLEEPING -> sleepUntil
                SwitchAvailability.AVAILABLE, SwitchAvailability.BUSY -> link.numericAtMs?.plus(FRESH_MS + 1)
                else -> null
            }
            return ModeSwitchState(state, if (state == SwitchAvailability.AVAILABLE) choices(model) else emptyList(), refreshAt)
        }

        /** Text-only, stale, busy or streaming cameras cannot be assumed idle. */
        fun availability(
            linkReady: Boolean, sleepPending: Boolean, model: Int?,
            status: RsdkProtocol.CameraStatus?, receivedAtMs: Long?, nowMs: Long,
        ): SwitchAvailability = when {
            !linkReady -> SwitchAvailability.NO_LINK
            sleepPending -> SwitchAvailability.SLEEPING
            choices(model).isEmpty() -> SwitchAvailability.MODEL_UNSUPPORTED
            status == null || receivedAtMs == null || nowMs - receivedAtMs !in 0L..FRESH_MS ->
                SwitchAvailability.NO_FRESH_STATUS
            status.status !in 0..2 || status.mode == 0x1A || status.mode == 0x23 -> SwitchAvailability.BUSY
            else -> SwitchAvailability.AVAILABLE
        }

        /** Only a fresh numeric observation confirms the current mode, never the command reply. */
        fun observed(status: RsdkProtocol.CameraStatus?): ShootingMode? =
            entries.firstOrNull { it.wireId == status?.mode }
    }
}

internal data class RemoteCameraTarget(val address: String, val name: String, val modelId: Int?)
