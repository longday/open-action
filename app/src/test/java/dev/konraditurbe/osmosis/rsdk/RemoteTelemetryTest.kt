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

    private fun snapshot(numeric: RsdkProtocol.CameraStatus?, text: RsdkProtocol.ModeInfo?): GpsSyncState.RemoteStatus {
        val link = CameraLinks.Link(CameraLinks.Key("A", 1), Unit)
        if (numeric != null) link.observeNumeric(numeric, 1)
        link.text = text
        return link.telemetry()
    }

    @Test fun textOnlyDoesNotInventRecordingBatteryOrSd() {
        val s = snapshot(null, RsdkProtocol.ModeInfo("VIDEO", "4K50 RS+"))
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
        val s = snapshot(status(), null)
        assertEquals("4K 4:3 · 50 fps · RS+", s.shootingDetails)
        assertEquals(15096L, s.sdRemainingMb)
        assertEquals(72, s.cameraBattery)
        assertEquals(10, s.recordSeconds)
    }

    @Test fun prerecordAndPhotoDoNotAppearAsVideoRecording() {
        val pre = snapshot(status(phase = 5), null)
        assertTrue(pre.preRecording)
        assertNull(pre.recording)
        assertNull(pre.recordSeconds)
        val photo = snapshot(status(mode = 5), null)
        assertEquals(false, photo.recording)
        assertNull(photo.shootingDetails)
        assertNull(photo.recordSeconds)
    }

    @Test fun truncatedOrIndeterminateCapacityIsNotReportedAsFree() {
        val short = snapshot(status(size = 7), null)
        assertNull(short.cameraBattery)
        assertNull(short.sdRemainingMb)
        assertNull(snapshot(status(cap = 0), null).sdRemainingMb)
        assertNull(snapshot(status(cap = -1), null).sdRemainingMb)
        assertEquals(2_147_483_648L, snapshot(status(cap = Int.MIN_VALUE), null).sdRemainingMb)
    }

    @Test fun countsAreModeSpecificAndHeatIsIndependent() {
        val video = snapshot(status(), null)
        assertEquals(3723L, video.remainingRecordingSeconds)
        assertNull(video.remainingPhotos)
        assertEquals(2, video.cameraTemperature)
        val photo = snapshot(status(mode = 5), null)
        assertEquals(365L, photo.remainingPhotos)
        assertNull(photo.remainingRecordingSeconds)
        val conflict = snapshot(status(), RsdkProtocol.ModeInfo("PHOTO", "L"))
        assertNull(conflict.remainingRecordingSeconds)
        assertNull(conflict.remainingPhotos)
        assertEquals(2, conflict.cameraTemperature)
    }

    @Test fun quickSwitchIsDifferentFromShutter() {
        assertArrayEquals(byteArrayOf(2, 1, 0, 0), RsdkProtocol.quickSwitchPress())
        assertArrayEquals(byteArrayOf(1, 1, 0, 0), RsdkProtocol.shutterPress())
    }

    @Test fun blankParametersOnlyAllowCompatibleNumericDetails() {
        assertEquals("4K 4:3 · 50 fps · RS+",
            snapshot(status(), RsdkProtocol.ModeInfo("VIDEO", " ")).shootingDetails)
    }

    @Test fun explicitChangesReplaceTheFormatAndCannotReviveAnOlderResolution() {
        val link = CameraLinks.Link(CameraLinks.Key("A", 1), Unit)
        val partial = status().copy(resolution = 255, fps = 4, eis = 2)
        link.observeNumeric(partial, 1)
        assertEquals("48 fps · HS", link.telemetry().shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "4K48 HS")
        link.observeNumeric(partial.copy(resolution = 45), 2)
        assertEquals("2.7K 16:9 · 48 fps · HS", link.telemetry().shootingDetails)
        link.observeNumeric(partial.copy(fps = 6), 3)
        assertEquals("60 fps · HS", link.telemetry().shootingDetails)
        link.observeNumeric(partial, 4)
        assertEquals("48 fps · HS", link.telemetry().shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "4K48 HS")
        link.observeNumeric(partial.copy(eis = 1), 5)
        assertEquals("48 fps · RS", link.telemetry().shootingDetails)
    }

    @Test fun blankTextDoesNotRepeatAnOldParameterLineOrMaskCompatibleNumericFields() {
        val link = CameraLinks.Link(CameraLinks.Key("A", 1), Unit)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "4K48 HS")
        link.text = RsdkProtocol.ModeInfo("VIDEO", "")
        assertEquals("4K", link.telemetry().shootingDetails)
        link.observeNumeric(status().copy(resolution = 255, fps = 4, eis = 2), 1)
        assertEquals("4K · 48 fps · HS", link.telemetry().shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "2.7K48 HS")
        assertEquals("2.7K48 HS", link.telemetry().shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "")
        assertEquals("2.7K · 48 fps · HS", link.telemetry().shootingDetails)
        link.observeNumeric(status().copy(resolution = 254, fps = 4, eis = 2), 2)
        assertEquals("48 fps · HS", link.telemetry().shootingDetails)
    }

    @Test fun modeChangesDiscardResolutionEvenWhenReturningToVideo() {
        val link = CameraLinks.Link(CameraLinks.Key("A", 1), Unit)
        val partial = status().copy(resolution = 255, fps = 4, eis = 2)
        link.observeNumeric(partial, 1)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "4K48 HS")
        link.text = RsdkProtocol.ModeInfo("PHOTO", "")
        assertNull(link.telemetry().shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "")
        assertNull(link.telemetry().shootingDetails)
        link.observeNumeric(partial, 2)
        assertEquals("48 fps · HS", link.telemetry().shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "4K48 HS")
        link.observeNumeric(status(mode = 5), 3)
        assertNull(link.telemetry().shootingDetails)
        link.observeNumeric(partial, 4)
        assertEquals("48 fps · HS", link.telemetry().shootingDetails)
    }

    @Test fun selectionAndReconnectionUseOnlyTheCurrentLinksFormat() {
        val links = CameraLinks<Unit>()
        val a = CameraLinks.Key("A", 1)
        val b = CameraLinks.Key("B", 1)
        val replacement = CameraLinks.Key("A", 2)
        val partial = status().copy(resolution = 255, fps = 4, eis = 2)
        links.open(a, Unit)
        links.get(a)!!.text = RsdkProtocol.ModeInfo("VIDEO", "4K48 HS")
        links.open(b, Unit)
        links.get(b)!!.observeNumeric(partial, 1)
        assertEquals("48 fps · HS", links.get(b)!!.telemetry().shootingDetails)
        links.get(a)!!.observeNumeric(partial, 2)
        assertEquals("4K · 48 fps · HS", links.get(a)!!.telemetry().shootingDetails)
        links.close(a)
        links.open(replacement, Unit)
        links.get(replacement)!!.observeNumeric(partial, 3)
        assertEquals("48 fps · HS", links.get(replacement)!!.telemetry().shootingDetails)
    }

    @Test fun aTextModeWithNoNewParametersDoesNotInheritOldNumericSettings() {
        assertNull(snapshot(status(), RsdkProtocol.ModeInfo("PHOTO", "")).shootingDetails)
    }
}
