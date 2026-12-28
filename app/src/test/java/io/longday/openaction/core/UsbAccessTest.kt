package io.longday.openaction.core

import io.longday.openaction.core.UsbAccess.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAccessTest {
    private val access = UsbAccess<Any>()
    private val first = Any()
    private val second = Any()

    private fun discover(device: Any = first, granted: Boolean = false, classes: Set<Int> = setOf(6)) {
        access.discover(true, listOf(device), { classes }, { granted })
    }

    @Test fun unavailableHostAndEmptyBusNeverInspectDevices() {
        for (host in listOf(false, true)) {
            access.discover(host, if (host) emptyList() else listOf(first), { error("no device") }, { error("no permission") })
            assertEquals(if (host) Status.DETACHED else Status.NO_HOST, access.status)
            assertFalse(access.status.attached)
        }
    }

    @Test fun unknownOrMissingInterfacesNeverRequestAccessEvenWhenAlreadyGranted() {
        for (classes in listOf(emptySet(), setOf(3, 14, 255))) {
            access.discover(true, listOf(first), { classes }, { error("unsupported device") })
            assertEquals(Status.UNSUPPORTED, access.status)
            assertTrue(access.status.attached)
            assertFalse(access.request(access.attachment!!, 1))
        }
    }

    @Test fun denialPersistsUntilExplicitRetryAndGrantIsRechecked() {
        discover()
        val selected = access.attachment!!
        assertEquals(Status.ASK, access.status)
        assertTrue(access.request(selected, 1))
        assertFalse(access.request(selected, 2))
        discover()
        access.result(1)
        discover()
        assertEquals(Status.DENIED, access.status)
        assertTrue(access.request(selected, 2))
        discover(granted = true)
        access.result(2)
        assertEquals(Status.AUTHORIZED, access.status)
        assertFalse(access.request(selected, 3))
        discover()
        assertEquals(Status.ASK, access.status)
    }

    @Test fun detachInvalidatesPendingPromptEvenWhenDeviceAddressIsReused() {
        discover()
        val stale = access.attachment!!
        access.request(stale, 1)
        access.detach()
        assertNull(access.attachment)
        assertNull(access.pending)
        discover()
        assertFalse(access.request(stale, 2))
        assertTrue(access.request(access.attachment!!, 3))
        access.result(1)
        assertEquals(Status.WAITING, access.status)
        assertEquals(3L, access.pending)
    }

    @Test fun replacementModeChangeAndMultipleDevicesRequireFreshSelection() {
        discover()
        val stale = access.attachment!!
        access.request(stale, 1)
        discover(second)
        access.result(1)
        assertEquals(Status.ASK, access.status)
        assertFalse(access.request(stale, 2))
        val oldMode = access.attachment!!
        discover(second, classes = setOf(8, 255))
        assertFalse(access.request(oldMode, 3))
        assertTrue(access.request(access.attachment!!, 4))
        access.discover(true, listOf(first, second), { error("ambiguous") }, { error("ambiguous") })
        assertEquals(Status.MULTIPLE, access.status)
        assertNull(access.pending)
        assertNull(access.attachment)
    }
}
