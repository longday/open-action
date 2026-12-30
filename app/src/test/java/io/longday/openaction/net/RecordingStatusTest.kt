package io.longday.openaction.net

import io.longday.openaction.camera.CameraSession
import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingStatusTest {
    /** The camera passes through 41 before 81 and through c1 before 01. */
    @Test fun onlyTheStartOfARecordingIsReported() {
        val session = CameraSession({}, 9004, true)
        var starts = 0
        session.onRecording = { starts++ }
        val seen = listOf(0x01, 0x41, 0x81, 0x81, 0xC1, 0x01, 0x81).map {
            session.applyStatusFrameForTest(0x02, 0x80, ByteArray(13).also { p -> p[0] = it.toByte() })
            session.recording
        }
        assertEquals(listOf(false, false, true, true, false, false, true), seen)
        assertEquals(2, starts)
    }
}
