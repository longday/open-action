package dev.konraditurbe.osmosis.rsdk

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class RemoteTelemetryTest {
    private fun status(mode: Int = 1, phase: Int = 3, size: Int = 38, cap: Int = 15096): RsdkProtocol.CameraStatus {
        val p = ByteArray(size)
        p[0] = mode.toByte(); p[1] = phase.toByte(); p[2] = 103; p[3] = 5; p[4] = 3; p[5] = 10
        if (size >= 38) {
            p[30] = 2; p[37] = 72
            ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN).putInt(15, cap).putInt(19, 365).putInt(23, 3723)
        }
        return RsdkProtocol.parseCameraStatus(p)!!
    }

    @Test fun textOnlyDoesNotInventRecordingBatteryOrSd() {
        val s = remoteTelemetry(null, RsdkProtocol.ModeInfo("VIDEO", "4K50 RS+"))
        assertEquals("VIDEO", s.mode)
        assertEquals("4K50 RS+", s.shootingDetails)
        assertNull(s.recording)
        assertNull(s.sdRemainingMb)
        assertNull(s.cameraBattery)
        assertNull(s.remainingPhotos)
        assertNull(s.remainingRecordingSeconds)
        assertNull(s.cameraTemperature)
    }

    @Test fun decodesPublishedVideoEnumsAndSdCapacity() {
        val s = remoteTelemetry(status(), null)
        assertEquals("4K 4:3 · 50 fps · RS+", s.shootingDetails)
        assertEquals(15096L, s.sdRemainingMb)
        assertEquals(72, s.cameraBattery)
        assertEquals(10, s.recordSeconds)
    }

    @Test fun prerecordAndPhotoDoNotAppearAsVideoRecording() {
        val pre = remoteTelemetry(status(phase = 5), null)
        assertTrue(pre.preRecording)
        assertNull(pre.recording)
        assertNull(pre.recordSeconds)
        val photo = remoteTelemetry(status(mode = 5), null)
        assertEquals(false, photo.recording)
        assertNull(photo.shootingDetails)
        assertNull(photo.recordSeconds)
    }

    @Test fun truncatedOrIndeterminateCapacityIsNotReportedAsFree() {
        val short = remoteTelemetry(status(size = 7), null)
        assertNull(short.cameraBattery)
        assertNull(short.sdRemainingMb)
        assertNull(remoteTelemetry(status(cap = 0), null).sdRemainingMb)
        assertNull(remoteTelemetry(status(cap = -1), null).sdRemainingMb)
        assertEquals(2_147_483_648L, remoteTelemetry(status(cap = Int.MIN_VALUE), null).sdRemainingMb)
    }

    @Test fun countsAreModeSpecificAndHeatIsIndependent() {
        val video = remoteTelemetry(status(), null)
        assertEquals(3723L, video.remainingRecordingSeconds)
        assertNull(video.remainingPhotos)
        assertEquals(2, video.cameraTemperature)
        val photo = remoteTelemetry(status(mode = 5), null)
        assertEquals(365L, photo.remainingPhotos)
        assertNull(photo.remainingRecordingSeconds)
        val conflict = remoteTelemetry(status(), RsdkProtocol.ModeInfo("PHOTO", "L"))
        assertNull(conflict.remainingRecordingSeconds)
        assertNull(conflict.remainingPhotos)
        assertEquals(2, conflict.cameraTemperature)
    }

    @Test fun quickSwitchIsDifferentFromShutter() {
        assertArrayEquals(byteArrayOf(2, 1, 0, 0), RsdkProtocol.quickSwitchPress())
        assertArrayEquals(byteArrayOf(1, 1, 0, 0), RsdkProtocol.shutterPress())
    }

    @Test fun aTextModeWithNoNewParametersDoesNotInheritOldNumericSettings() {
        assertNull(remoteTelemetry(status(), RsdkProtocol.ModeInfo("PHOTO", "")).shootingDetails)
    }
}
