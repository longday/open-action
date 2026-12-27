package io.longday.openaction.rsdk

import org.junit.Assert.*
import org.junit.Test

class HighlightDispatchTest {
    private val links = CameraLinks<String>()
    private val selected = CameraLinks.Key("camera-A", 1)
    private val other = CameraLinks.Key("camera-B", 1)
    private val model = 0xFF44
    private var writes = 0

    init {
        links.open(selected, "A")
        links.open(other, "B")
        links.get(selected)!!.markConnected()
        links.get(other)!!.markConnected()
    }

    private fun observe(mode: Int, status: Int, key: CameraLinks.Key = selected, at: Long = 1_000) {
        links.get(key)!!.observeNumeric(RsdkProtocol.CameraStatus(mode,status,0,0,0,null), at)
    }

    private fun send(expected: CameraLinks.Key = selected, current: CameraLinks.Key? = selected,
                     bodyModel: Int? = model, now: Long = 1_100, accepted: Boolean = true) =
        HighlightDispatch.sendOnce(links, expected, current, bodyModel, now, send = {
            assertEquals("A", it)
            writes++
            accepted
        })

    @Test fun throwingSendIsReportedOnceWithoutRetry() {
        observe(1, 3)
        val cause = SecurityException("Write denied")
        val errors = mutableListOf<Throwable>()
        assertFalse(HighlightDispatch.sendOnce(links, selected, selected, model, 1_100, send = {
            writes++
            throw cause
        }, onError = { errors += it }))
        assertEquals(1, writes)
        assertEquals(listOf(cause), errors)
    }

    @Test fun exactQuickSwitchPayload() {
        assertArrayEquals(byteArrayOf(2,1,0,0), RsdkProtocol.quickSwitchPress())
        assertEquals(0, RsdkProtocol.SET_GENERAL)
        assertEquals(0x11, RsdkProtocol.ID_KEY_REPORT)
    }

    @Test fun action6NeverOffersOrSendsHighlightsWhileOtherSupportedCamerasCan() {
        for (mode in listOf(1, 0, 0x0A)) {
            observe(mode, 3)
            assertFalse(HighlightDispatch.eligible(links, selected, selected, 0xFF55, 1_100))
            assertFalse(send(bodyModel = 0xFF55))
        }
        assertEquals(0, writes)
        observe(1, 3)
        assertTrue(send(bodyModel = 0xFF33))
        assertTrue(send(bodyModel = 0xFF44))
        assertEquals(2, writes)
    }

    @Test fun onlyDocumentedModesCanSendWhileRecording() {
        for (mode in listOf(1,0,0x0A)) {
            observe(mode,3)
            assertTrue(send())
        }
        for (mode in listOf(0x28,2,5,0x38,0xFF)) {
            observe(mode,3)
            assertFalse(send())
        }
        assertEquals(3,writes)
    }

    @Test fun rejectsIdlePreRecordingUnknownStatusAndConflictingText() {
        for (status in listOf(0,1,2,4,5,0xFF)) {
            observe(1,status)
            assertFalse(send())
        }
        observe(1,3)
        links.get(selected)!!.text = RsdkProtocol.ModeInfo("Photo", "")
        assertFalse(send())
        assertEquals(0,writes)
    }

    @Test fun rejectsTextOnlyOldOrFutureTelemetryAndUnknownModels() {
        links.get(selected)!!.text = RsdkProtocol.ModeInfo("Video", "")
        assertFalse(send())
        observe(1,3)
        assertFalse(send(now = 2_501))
        assertFalse(send(now = 999))
        assertFalse(send(bodyModel = null))
        assertFalse(send(bodyModel = 0xFF66))
        assertEquals(0,writes)
        assertTrue(send(now = 2_500))
    }

    @Test fun rejectsOtherReplacedOrDisconnectedLinks() {
        observe(1,3); observe(1,3,other)
        assertFalse(send(expected=other))
        assertFalse(send(current=other))
        links.close(selected)
        assertFalse(send())
        val replacement = CameraLinks.Key("camera-A", 2)
        links.open(replacement, "A")
        observe(1,3,replacement)
        assertFalse(send(current=replacement))
        assertFalse(send(expected=replacement,current=replacement))
        assertEquals(0,writes)
    }

    @Test fun acceptedStopLatchesUntilAnActualIdleObservationAndRejectedStopDoesNot() {
        observe(1,3)
        val link = links.get(selected)!!
        assertFalse(link.dispatchRecording(false) { _, _ -> false })
        assertTrue(send())
        assertTrue(link.dispatchRecording(false) { _, _ -> true })
        observe(1,3)
        assertFalse(send())
        observe(1,5)
        assertFalse(send())
        observe(1,1)
        assertFalse(send())
        observe(1,3)
        assertTrue(send())
        assertEquals(2,writes)
    }

    @Test fun groupStopSuppressesOnlyTheTargetAndRejectedHighlightDoesNotReplay() {
        observe(1,3); observe(1,3,other)
        assertFalse(send(accepted=false))
        assertEquals(1,writes)
        RecordingGroup.enqueue(links, listOf(RecordingGroup.Target("B", other)), false, send = { _, _ -> true })
        assertTrue(send())
        assertFalse(HighlightDispatch.eligible(links,other,other,model,1_100))
        links.close(selected)
        assertFalse(send())
        assertEquals(2,writes)
    }
}
