package dev.konraditurbe.osmosis.rsdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemotePanelTest {
    @Test fun textualModeDoesNotInventRecordingStatusAndDisconnectClearsIt() {
        GpsSyncState.set(GpsSyncState.Phase.STARTING, "Action 6")
        try {
            GpsSyncState.updateRemoteStatus("VIDEO", true)
            assertNull(GpsSyncState.remoteStatus.recording)
            GpsSyncState.set(GpsSyncState.Phase.ACTIVE)
            GpsSyncState.updateRemoteStatus("VIDEO · 4K50", null)
            assertEquals("VIDEO · 4K50", GpsSyncState.remoteStatus.mode)
            assertNull(GpsSyncState.remoteStatus.recording)
            GpsSyncState.updateRemoteStatus("VIDEO · 4K50", true)
            assertEquals(true, GpsSyncState.remoteStatus.recording)
        } finally {
            GpsSyncState.set(GpsSyncState.Phase.STOPPED)
        }
        assertEquals(GpsSyncState.RemoteStatus(), GpsSyncState.remoteStatus)
    }

    @Test fun startAndStopHaveDistinctExplicitCommandPayloads() {
        fun record(start: Boolean): Int {
            val packet = RsdkProtocol.frame(
                RsdkProtocol.SET_CAMERA, RsdkProtocol.ID_RECORD_CTRL, RsdkProtocol.CMD_WAIT_RESULT,
                RsdkProtocol.recordControl(25, start), 70,
            )
            val decoded = requireNotNull(RsdkProtocol.parse(packet))
            assertEquals(RsdkProtocol.ID_RECORD_CTRL, decoded.cmdId)
            return decoded.payload[4].toInt()
        }
        assertEquals(0, record(true))
        assertEquals(1, record(false))
    }
}
