package io.longday.openaction.rsdk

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
        return link.telemetry(5L)
    }

    @Test fun modeUpdatesCannotExtendRecordingOrMeasurementsPastTheNumericDeadline() {
        val link = CameraLinks.Link(CameraLinks.Key("A", 1), Unit)
        link.observeNumeric(status(), 100)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "4K50")
        assertEquals(10, link.telemetry(4100).recordSeconds)
        val expired = link.telemetry(4101)
        assertEquals("VIDEO", expired.mode)
        assertEquals("4K50", expired.shootingDetails)
        assertNull(expired.recording)
        assertNull(expired.recordSeconds)
        assertNull(expired.cameraBattery)
        assertNull(expired.sdRemainingMb)
        assertNull(expired.remainingRecordingSeconds)
        assertNull(expired.cameraTemperature)
        link.observeNumeric(status(phase = 0), 4600)
        assertEquals(false, link.telemetry(4600).recording)
        assertEquals(72, link.telemetry(4600).cameraBattery)
    }

    @Test fun recordingOnAnyConnectedCameraCountsWhileItsReportIsFresh() {
        val links = CameraLinks<String>()
        val idle = CameraLinks.Key("A", 1)
        val busy = CameraLinks.Key("B", 1)
        links.open(idle, "A")
        links.open(busy, "B")
        links.get(idle)!!.apply { markConnected(); observeNumeric(status(phase = 0), 100) }
        links.get(busy)!!.apply { markConnected(); observeNumeric(status(), 100) }
        assertTrue(links.recording(4100))
        assertFalse(links.recording(4101))
        links.get(busy)!!.observeNumeric(status(), 5000)
        assertTrue(links.recording(5000))
        links.close(busy)
        assertFalse(links.recording(5000))
    }

    @Test fun identicalReportsExtendOnlyTheirOwnCurrentLink() {
        val links = CameraLinks<Unit>()
        val a = CameraLinks.Key("A", 1)
        val b = CameraLinks.Key("B", 1)
        links.open(a, Unit)
        links.open(b, Unit)
        val report = status(phase = 5)
        links.get(a)!!.observeNumeric(report, 0)
        links.get(b)!!.observeNumeric(report, 0)
        links.get(a)!!.observeNumeric(report, 3000)
        assertTrue(links.get(a)!!.telemetry(4500).preRecording)
        assertEquals(GpsSyncState.RemoteStatus(), links.get(b)!!.telemetry(4500))
        links.close(a)
        val replacement = CameraLinks.Key("A", 2)
        links.open(replacement, Unit)
        assertNull(links.get(a))
        assertEquals(GpsSyncState.RemoteStatus(), links.get(replacement)!!.telemetry(4500))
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
        assertEquals("48 fps · HS", link.telemetry(5L).shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "4K48 HS")
        link.observeNumeric(partial.copy(resolution = 45), 2)
        assertEquals("2.7K 16:9 · 48 fps · HS", link.telemetry(5L).shootingDetails)
        link.observeNumeric(partial.copy(fps = 6), 3)
        assertEquals("60 fps · HS", link.telemetry(5L).shootingDetails)
        link.observeNumeric(partial, 4)
        assertEquals("48 fps · HS", link.telemetry(5L).shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "4K48 HS")
        link.observeNumeric(partial.copy(eis = 1), 5)
        assertEquals("48 fps · RS", link.telemetry(5L).shootingDetails)
    }

    @Test fun blankTextDoesNotRepeatAnOldParameterLineOrMaskCompatibleNumericFields() {
        val link = CameraLinks.Link(CameraLinks.Key("A", 1), Unit)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "4K48 HS")
        link.text = RsdkProtocol.ModeInfo("VIDEO", "")
        assertEquals("4K", link.telemetry(5L).shootingDetails)
        link.observeNumeric(status().copy(resolution = 255, fps = 4, eis = 2), 1)
        assertEquals("4K · 48 fps · HS", link.telemetry(5L).shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "2.7K48 HS")
        assertEquals("2.7K48 HS", link.telemetry(5L).shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "")
        assertEquals("2.7K · 48 fps · HS", link.telemetry(5L).shootingDetails)
        link.observeNumeric(status().copy(resolution = 254, fps = 4, eis = 2), 2)
        assertEquals("48 fps · HS", link.telemetry(5L).shootingDetails)
    }

    @Test fun modeChangesDiscardResolutionEvenWhenReturningToVideo() {
        val link = CameraLinks.Link(CameraLinks.Key("A", 1), Unit)
        val partial = status().copy(resolution = 255, fps = 4, eis = 2)
        link.observeNumeric(partial, 1)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "4K48 HS")
        link.text = RsdkProtocol.ModeInfo("PHOTO", "")
        assertNull(link.telemetry(5L).shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "")
        assertNull(link.telemetry(5L).shootingDetails)
        link.observeNumeric(partial, 2)
        assertEquals("48 fps · HS", link.telemetry(5L).shootingDetails)
        link.text = RsdkProtocol.ModeInfo("VIDEO", "4K48 HS")
        link.observeNumeric(status(mode = 5), 3)
        assertNull(link.telemetry(5L).shootingDetails)
        link.observeNumeric(partial, 4)
        assertEquals("48 fps · HS", link.telemetry(5L).shootingDetails)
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
        assertEquals("48 fps · HS", links.get(b)!!.telemetry(5L).shootingDetails)
        links.get(a)!!.observeNumeric(partial, 2)
        assertEquals("4K · 48 fps · HS", links.get(a)!!.telemetry(5L).shootingDetails)
        links.close(a)
        links.open(replacement, Unit)
        links.get(replacement)!!.observeNumeric(partial, 3)
        assertEquals("48 fps · HS", links.get(replacement)!!.telemetry(5L).shootingDetails)
    }

    @Test fun aTextModeWithNoNewParametersDoesNotInheritOldNumericSettings() {
        assertNull(snapshot(status(), RsdkProtocol.ModeInfo("PHOTO", "")).shootingDetails)
    }
}
