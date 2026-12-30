package io.longday.openaction.rsdk

import org.junit.Assert.*
import org.junit.Test

class CameraLinksTest {
    @Test fun camerasDoNotShareStateAndClosingOneLeavesTheOther() {
        val links = CameraLinks<String>()
        val a = CameraLinks.Key("A", 1)
        val b = CameraLinks.Key("B", 1)
        links.open(a, "GATT A")
        links.open(b, "GATT B")
        links.get(a)!!.text = RsdkProtocol.ModeInfo("PHOTO", "L")
        links.get(a)!!.markConnected()
        assertNull(links.get(b)!!.text)
        assertNull(links.ready(b))
        links.get(b)!!.markConnected()
        assertEquals("GATT A", links.close(a))
        assertNull(links.get(a))
        assertEquals("GATT B", links.ready(b)?.transport)
    }

    @Test fun eachCameraReportsItsOwnRecording() {
        fun status(value: Int) = RsdkProtocol.parseCameraStatus(byteArrayOf(1, value.toByte(), -1, 4, 2, 10, 0))!!
        val links = CameraLinks<String>()
        val selected = CameraLinks.Key("A", 1)
        val other = CameraLinks.Key("B", 1)
        for (key in listOf(selected, other)) {
            links.open(key, key.address)
            links.get(key)!!.markConnected()
            links.get(key)!!.observeNumeric(status(1), 1_000L)
        }
        // The screen follows this result: the other fields stay the same when a clip starts.
        assertTrue(links.get(other)!!.observeNumeric(status(3), 2_000L))
        assertFalse(links.get(other)!!.observeNumeric(status(3), 2_500L))
        assertFalse(links.recording(selected, 2_500L))
        assertTrue(links.recording(other, 2_500L))
        assertFalse(links.recording(other, 2_501L + CameraLinks.NUMERIC_FRESH_MS))
        assertTrue(links.get(other)!!.observeNumeric(status(1), 3_000L))
        assertFalse(links.recording(other, 3_000L))
        links.close(other)
        assertFalse(links.recording(other, 3_000L))
    }

    @Test fun oldGenerationCannotSelectUpdateOrCloseReplacement() {
        val links = CameraLinks<String>()
        val old = CameraLinks.Key("A", 10)
        val current = CameraLinks.Key("A", 11)
        links.open(old, "old")
        links.get(old)!!.markConnected()
        links.get(old)!!.text = RsdkProtocol.ModeInfo("VIDEO", "4K50")
        links.close(old)
        links.open(current, "new")
        assertNull(links.get(old))
        assertNull(links.ready(old))
        assertNull(links.close(old))
        assertNull(links.get(current)!!.text)
        assertNull(links.ready(current))
        links.get(current)!!.markConnected()
        assertEquals("new", links.ready(current)?.transport)
        // A service restart may reuse the same numeric generation and address, but not the key.
        assertNull(links.ready(CameraLinks.Key("A", 11)))
    }
}
