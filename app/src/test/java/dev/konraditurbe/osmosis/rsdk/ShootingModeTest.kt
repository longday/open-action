package dev.konraditurbe.osmosis.rsdk

import org.junit.Assert.*
import org.junit.Test

class ShootingModeTest {
    private fun status(mode: Int, state: Int) =
        RsdkProtocol.CameraStatus(mode, state, 0, 0, 0, null)

    @Test fun officialActionFourHyperlapseFrameMatchesEveryByte() {
        val frame = RsdkProtocol.frame(
            RsdkProtocol.SET_CAMERA, RsdkProtocol.ID_MODE_SWITCH, RsdkProtocol.CMD_OPTIONAL_RESPONSE,
            RsdkProtocol.modeSwitch(0xFF33, ShootingMode.HYPERLAPSE), 5,
        )
        val published = "AA 1B 00 01 00 00 00 00 05 00 57 EE 1D 04 00 00 33 FF 0A 01 47 39 36 F4 FA E1 D0"
            .split(' ').map { it.toInt(16).toByte() }.toByteArray()
        assertArrayEquals(published, frame)
    }

    @Test fun choicesAreModelSpecificAndDoNotGuessUnknownLensModes() {
        assertEquals(listOf(1, 5, 0, 2, 10), ShootingMode.choices(0xFF33).map { it.wireId })
        assertEquals(listOf(1, 5, 0, 2, 10, 0x28), ShootingMode.choices(0xFF44).map { it.wireId })
        assertEquals(ShootingMode.choices(0xFF44), ShootingMode.choices(0xFF55))
        assertEquals(listOf(0x38, 0x3F, 0x3A, 0x3C, 0x41, 0x43, 0x44, 0x4A),
            ShootingMode.choices(0xFF66).map { it.wireId })
        assertTrue(ShootingMode.choices(null).isEmpty())
        assertTrue(ShootingMode.choices(0xFF77).isEmpty())
    }

    @Test fun wireBuilderRejectsAnUnsupportedPair() {
        assertThrows(IllegalArgumentException::class.java) {
            RsdkProtocol.modeSwitch(0xFF33, ShootingMode.SUPERNIGHT)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RsdkProtocol.modeSwitch(0xFF55, ShootingMode.PANORAMIC_VIDEO)
        }
        val panoNight = RsdkProtocol.modeSwitch(0xFF66, ShootingMode.SINGLE_LENS_SUPERNIGHT)
        assertArrayEquals(byteArrayOf(0, 0, 0x66, 0xFF.toByte(), 0x4A, 1, 0x47, 0x39, 0x36), panoNight)
    }

    @Test fun onlyFreshNumericIdleStatusAllowsSwitching() {
        assertTrue(ShootingMode.canSwitch(status(1, 1), 1_000, 5_000))
        assertFalse(ShootingMode.canSwitch(status(1, 1), 1_000, 5_001))
        assertFalse(ShootingMode.canSwitch(status(1, 1), 5_001, 5_000))
        assertFalse(ShootingMode.canSwitch(null, 1_000, 1_100))
        assertFalse(ShootingMode.canSwitch(status(1, 3), 1_000, 1_100))
        assertFalse(ShootingMode.canSwitch(status(5, 3), 1_000, 1_100))
        assertFalse(ShootingMode.canSwitch(status(1, 5), 1_000, 1_100))
        assertFalse(ShootingMode.canSwitch(status(0x1A, 1), 1_000, 1_100))
        assertFalse(ShootingMode.canSwitch(status(0x23, 1), 1_000, 1_100))
    }

    @Test fun observedModeRemainsIndependentOfRequestedMode() {
        assertEquals(ShootingMode.VIDEO, ShootingMode.observed(status(1, 1)))
        assertEquals(ShootingMode.SINGLE_LENS_SUPERNIGHT, ShootingMode.observed(status(0x4A, 1)))
        assertNull(ShootingMode.observed(status(0xEE, 1)))
        assertNull(ShootingMode.observed(null))
        assertTrue(status(0x3F, 1).photoMode)
    }

    @Test fun shutterSendsShortPressInsteadOfVideoStart() {
        assertArrayEquals(byteArrayOf(1, 1, 0, 0), RsdkProtocol.shutterPress())
    }
}
