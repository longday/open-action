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

    @Test fun directQuickSwitchOnlyTogglesKnownActionSixPhotoAndVideo() {
        assertEquals(ShootingMode.PHOTO, ShootingMode.quickTarget(0xFF55, status(1, 1)))
        assertEquals(ShootingMode.VIDEO, ShootingMode.quickTarget(0xFF55, status(5, 1)))
        assertNull(ShootingMode.quickTarget(0xFF44, status(1, 1)))
        assertNull(ShootingMode.quickTarget(0xFF55, status(10, 1)))
        assertNull(ShootingMode.quickTarget(0xFF55, null))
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

    @Test fun availabilityReportsTheFirstBlocker() {
        val idle = status(1, 1)
        fun availability(ready: Boolean = true, sleeping: Boolean = false, model: Int? = 0xFF55,
            numeric: RsdkProtocol.CameraStatus? = idle, received: Long? = 1_000L) =
            ShootingMode.availability(ready, sleeping, model, numeric, received, 5_000)
        assertEquals(SwitchAvailability.NO_LINK, availability(ready = false, sleeping = true))
        assertEquals(SwitchAvailability.SLEEPING, availability(sleeping = true, model = null))
        assertEquals(SwitchAvailability.MODEL_UNSUPPORTED, availability(model = 0xFF77, received = 999))
        assertEquals(SwitchAvailability.NO_FRESH_STATUS, availability(numeric = null))
        assertEquals(SwitchAvailability.NO_FRESH_STATUS, availability(numeric = status(1, 3), received = 999))
        assertEquals(SwitchAvailability.BUSY, availability(numeric = status(1, 3)))
        assertEquals(SwitchAvailability.BUSY, availability(numeric = status(0x23, 1)))
        assertEquals(SwitchAvailability.AVAILABLE, availability())
    }

    @Test fun availabilityPreservesTheNumericStatusAndModelGate() {
        val flags = listOf(false, true)
        val statuses = listOf(null, status(1, 0), status(1, 1), status(1, 2), status(1, 3),
            status(5, 3), status(1, 5), status(0x1A, 1), status(0x23, 1))
        for (ready in flags) for (sleeping in flags)
        for (model in listOf(null, 0xFF33, 0xFF44, 0xFF55, 0xFF66, 0xFF77))
        for (numeric in statuses) for (received in listOf(null, 999L, 1_000L, 5_000L, 5_001L)) {
            val wasAllowed = ready && !sleeping && ShootingMode.choices(model).isNotEmpty() &&
                numeric != null && received != null && 5_000L - received in 0L..4_000L &&
                numeric.status in 0..2 && numeric.mode != 0x1A && numeric.mode != 0x23
            val result = ShootingMode.availability(ready, sleeping, model, numeric, received, 5_000)
            assertEquals("$ready $sleeping $model $numeric $received", wasAllowed, result == SwitchAvailability.AVAILABLE)
        }
    }

    @Test fun identicalStatusRestoresChoicesAndMovesTheFreshnessDeadline() {
        val link = CameraLinks.Link(CameraLinks.Key("A", 1), Unit)
        link.markConnected()
        val idle = status(1, 1)
        fun state(now: Long) = ShootingMode.switchState(link, null, 0xFF55, now)
        link.observeNumeric(idle, 1_000)
        val fresh = state(5_000)
        assertEquals(ShootingMode.choices(0xFF55), fresh.choices)
        assertEquals(5_001L, fresh.refreshAtMs)
        val stale = state(fresh.refreshAtMs!!)
        assertEquals(SwitchAvailability.NO_FRESH_STATUS, stale.availability)
        assertTrue(stale.choices.isEmpty())
        assertNull(stale.refreshAtMs)
        link.observeNumeric(idle, 5_100)
        assertEquals(fresh.choices, state(5_100).choices)
        assertEquals(9_101L, state(5_100).refreshAtMs)
        link.observeNumeric(status(1, 3), 6_000)
        assertEquals(SwitchAvailability.BUSY, state(6_000).availability)
        assertEquals(10_001L, state(6_000).refreshAtMs)
        assertEquals(SwitchAvailability.NO_FRESH_STATUS, state(10_001).availability)
    }

    @Test fun sleepOverridesFreshnessOnlyUntilTheOriginalLinksDeadline() {
        val key = CameraLinks.Key("A", 1)
        val link = CameraLinks.Link(key, Unit)
        val sleep = SleepIntent()
        fun state(now: Long) = ShootingMode.switchState(link, sleep, 0xFF55, now)
        link.markConnected()
        link.observeNumeric(status(1, 1), 1_000)
        sleep.markQueued(key, 1_100)
        val pending = state(1_100)
        assertEquals(SwitchAvailability.SLEEPING, pending.availability)
        assertTrue(pending.choices.isEmpty())
        assertEquals(9_100L, pending.refreshAtMs)
        assertEquals(SwitchAvailability.NO_FRESH_STATUS, state(9_100).availability)

        sleep.markQueued(key, 10_000)
        link.observeNumeric(status(1, 1), 17_000)
        assertEquals(SwitchAvailability.SLEEPING, state(17_999).availability)
        assertEquals(SwitchAvailability.AVAILABLE, state(18_000).availability)
        assertEquals(21_001L, state(18_000).refreshAtMs)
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
