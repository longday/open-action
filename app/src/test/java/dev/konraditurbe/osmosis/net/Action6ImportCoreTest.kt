package dev.konraditurbe.osmosis.net

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class Action6ImportCoreTest {
    private val jpeg = byteArrayOf(-1, -40, 23, 45, -1, -39)

    @Test fun identitySeparatesCamerasAndStores() {
        val a = action6PhotoIdentity("ab:CD", 0, "DCIM/a.JPG")
        assertEquals(a, action6PhotoIdentity("AB:CD", 0, "DCIM/a.JPG"))
        assertNotEquals(a, action6PhotoIdentity("AB:CE", 0, "DCIM/a.JPG"))
        assertNotEquals(a, action6PhotoIdentity("AB:CD", 1, "DCIM/a.JPG"))
        assertNotEquals(a, action6PhotoIdentity("AB:CD", 0, "DCIM/b.JPG"))
    }

    @Test fun streamRetainsExactBytesAndAcceptsSplitMarkers() {
        val bytes = ByteArrayOutputStream()
        val checker = JpegOutput(bytes)
        checker.write(jpeg[0].toInt())
        checker.write(jpeg, 1, 4)
        assertFalse(checker.complete)
        checker.write(jpeg[5].toInt())
        assertTrue(checker.complete)
        assertArrayEquals(jpeg, bytes.toByteArray())
    }

    @Test fun rejectsEmptyTruncatedAndNonJpegBodies() {
        assertFalse(JpegOutput(ByteArrayOutputStream()).complete)
        assertFalse(JpegOutput(ByteArrayOutputStream()).apply { write(jpeg, 0, 5) }.complete)
        assertFalse(JpegOutput(ByteArrayOutputStream()).apply { write("<html>".toByteArray()) }.complete)
    }
}
