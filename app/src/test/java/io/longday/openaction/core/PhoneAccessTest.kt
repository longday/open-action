package io.longday.openaction.core

import io.longday.openaction.core.PhoneAccess.*
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneAccessTest {
    private val states = mapOf(BLUETOOTH to true, LOCATION to false, AUTOSTART to null)

    @Test fun asksForWhatIsMissingOrNeverChecked() {
        assertEquals(listOf(LOCATION, AUTOSTART), PhoneAccess.toAsk(states, emptySet(), emptySet()))
        assertEquals(listOf(LOCATION), PhoneAccess.toAsk(states, setOf("AUTOSTART"), emptySet()))
    }

    @Test fun openingASettingDoesNotHideAKnownRefusal() {
        assertEquals(listOf(LOCATION, AUTOSTART), PhoneAccess.toAsk(states, setOf("LOCATION"), emptySet()))
        assertEquals(listOf(AUTOSTART), PhoneAccess.toAsk(states, emptySet(), setOf("LOCATION")))
    }
}
