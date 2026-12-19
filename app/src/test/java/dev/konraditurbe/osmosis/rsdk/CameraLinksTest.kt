package dev.konraditurbe.osmosis.rsdk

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
