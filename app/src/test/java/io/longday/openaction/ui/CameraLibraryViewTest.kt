package io.longday.openaction.ui

import io.longday.openaction.rsdk.CameraReadings.Field
import io.longday.openaction.rsdk.CameraReadings.Reading
import io.longday.openaction.rsdk.GpsSyncState.Phase
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraLibraryViewTest {
    private val samples = mapOf(
        Field.BATTERY to Reading("75", 300_000),
        Field.FORMAT to Reading("4K", 119_999),
        Field.SPACE to Reading("23", 100_000),
        Field.TIME_LEFT to Reading("40", 120_000),
    )

    @Test fun streamRemainsReachableOnOtherSupportedCardsWhileOnlyTheOwnerShowsProgress() {
        val owner = LibraryStreamAction("AA")
        val other = LibraryStreamAction("BB")
        var progress: String? = "Connecting"
        val status: (String) -> String? = { address -> if (address == "AA") progress else null }
        owner.update({ true }, status)
        other.update({ true }, status)
        assertEquals("Connecting", owner.status)
        assertEquals(true, other.visible)
        assertEquals(null, other.status)

        progress = "Live"
        assertEquals(true, owner.update({ true }, status))
        assertEquals("Live", owner.status)
        progress = null
        assertEquals(true, owner.update({ true }, status))
        assertEquals(null, owner.status)
        assertEquals(true, owner.visible)
    }

    @Test fun losingModelSupportRemovesBothStreamRowAndStaleStatus() {
        val card = LibraryStreamAction("AA")
        card.update({ true }, { "Live" })
        card.update({ false }, { "Live" })
        assertEquals(false, card.visible)
        assertEquals(null, card.status)
    }

    @Test fun partialReconnectKeepsOldFormatAndStorageTogetherWithoutRefreshingTheirTime() {
        val groups = libraryMeasurements(samples, Phase.ACTIVE, setOf(Field.BATTERY))
        assertEquals(mapOf(
            null to listOf(Field.BATTERY),
            1L to listOf(Field.SPACE, Field.FORMAT),
            2L to listOf(Field.TIME_LEFT),
        ), groups)
    }

    @Test fun losingTheLinkDatesEvenPreviouslyFreshMeasurements() {
        for (phase in listOf(null, Phase.STOPPED, Phase.RECONNECTING, Phase.STARTING)) {
            val groups = libraryMeasurements(samples, phase, samples.keys)
            assertEquals(setOf(1L, 2L, 5L), groups.keys)
            assertEquals(listOf(Field.BATTERY), groups[5L])
        }
    }

    @Test fun invalidCachedNumbersAreMissingWithoutHidingValidFields() {
        val readings = mapOf(
            Field.TEMPERATURE to Reading("abc", 60_000),
            Field.BATTERY to Reading("", 60_000),
            Field.TIME_LEFT to Reading("-1", 60_000),
            Field.SPACE to Reading("0", 60_000),
        )
        assertEquals(mapOf(1L to listOf(Field.SPACE)), libraryMeasurements(readings, null, emptySet()))
    }

    @Test fun missingFieldsAndNormalTemperatureDoNotCreateReadings() {
        val readings = mapOf(Field.TEMPERATURE to Reading("0", 60_000))
        val groups = libraryMeasurements(readings, Phase.ACTIVE, setOf(Field.SPACE, Field.TEMPERATURE))
        assertEquals(emptyMap<Long?, List<Field>>(), groups)
    }
}
