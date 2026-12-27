package io.longday.openaction.drone

import io.longday.openaction.ble.CameraModel
import io.longday.openaction.duml.DjiMessage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DroneSerialTest {
    // Preserve the observed 20-byte shape and model tags, never actual aircraft identities.
    private val identity = "TESTAIRCRAFT00000001".toByteArray()
    private fun body(tag: Int) = byteArrayOf(5, 0, 0, tag.toByte()) + identity + byteArrayOf(1, 1, 1, 0)
    private fun tunnel(cmd: Int, payload: ByteArray) =
        DjiMessage(0xEEE9, 1, (cmd shl 16) or 0x5140, payload).encode()

    @Test fun `Neo 2 and Mavic 3 retain their own tags over BLE and datalink`() {
        for (tag in listOf(0x24, 0x11, 0x00, 0x7f, 0xff)) {
            val beacon = body(tag)
            for (found in listOf(DroneSerial.inPayload(beacon), DroneSerial.inTunnelFrame(tunnel(0x13, beacon)))) {
                assertArrayEquals(identity, found!!.first)
                assertEquals(tag, found.second)
            }
        }
    }

    @Test fun `missing tag or implausible identity does not supply a serial`() {
        assertNull(DroneSerial.inPayload(identity))
        assertNull(DroneSerial.inPayload(ByteArray(40)))
        assertNull(DroneSerial.inPayload(byteArrayOf(0x24) + identity.take(11).toByteArray()))
        assertNull(DroneSerial.inPayload(byteArrayOf(0x24) + identity + identity))
    }

    @Test fun `unrelated pushes and malformed inner frames are not evidence of identity`() {
        val valid = tunnel(0x08, body(0x11))
        for (invalid in listOf(
            tunnel(0x82, body(0x11)), valid.copyOf(1), valid.copyOf(valid.size - 1),
            valid.clone().apply { this[1] = 7 }, valid.clone().apply { this[9] = 3 },
        )) {
            assertNull(DroneSerial.inTunnelFrame(invalid))
            val session = DroneSession({}, knownSerial = identity to 0x11)
            session.observeTunnel(invalid)
            assertNull(session.serialForOpen(0))
        }
    }

    @Test fun `Neo 2 beacon without a challenge does not authorize the Mavic session`() {
        val logs = mutableListOf<String>()
        val session = DroneSession({ logs.add(it) })
        session.observeTunnel(tunnel(0x13, body(0x24)))
        assertNull(session.serialForOpen(0))
        assertTrue(logs.any { "challenge" in it })
        assertFalse(logs.any { String(identity) in it })
    }

    @Test fun `missing identity fails without logging beacon bytes`() {
        val logs = mutableListOf<String>()
        val session = DroneSession({ logs.add(it) })
        session.observeTunnel(tunnel(0x13, byteArrayOf(0x11) + "private".toByteArray()))
        session.observeTunnel(tunnel(0x08, ByteArray(24)))
        assertNull(session.serialForOpen(0))
        assertTrue(logs.any { "no aircraft serial" in it })
        assertFalse(logs.any { "private" in it || "70726976617465" in it })
    }

    @Test fun `cached BLE identity cannot authorize a missing or mismatched challenge`() {
        val session = DroneSession({}, knownSerial = identity to 0x11)
        session.observeTunnel(tunnel(0x08, ByteArray(0)))
        session.observeTunnel(tunnel(0x08, body(0x11).apply { this[4] = 0x41 }))
        assertNull(session.serialForOpen(0))
        session.observeTunnel(tunnel(0x08, body(0x11)))
        assertArrayEquals(identity, session.serialForOpen(0))
    }

    @Test fun `challenge can supply missing beacon identity but cannot be reused`() {
        val session = DroneSession({})
        session.observeTunnel(tunnel(0x08, body(0x11)))
        assertArrayEquals(identity, session.serialForOpen(0))
        assertNull(session.serialForOpen(1))
    }

    @Test fun `previous BLE approval is distinct from pending missing and rejected responses`() {
        assertEquals(DronePairing.Approval.GRANTED, DronePairing.approval(1))
        assertEquals(DronePairing.Approval.REQUIRED, DronePairing.approval(2))
        for (status in listOf(-1, 0, 3, 0xff)) {
            assertEquals(DronePairing.Approval.NOT_GRANTED, DronePairing.approval(status))
        }
    }

    @Test fun `model clues alone cannot promote Neo 2 or Mini 3 to verified QuickTransfer`() {
        for ((id, name) in listOf(0x007e to "DJI-NEO2", 0x0075 to "Mini 3")) {
            val model = CameraModel.resolve(id, name)
            assertFalse(model.verified)
            assertFalse(model.isDrone)
        }
        val mavic = CameraModel.resolve(0x0070, null)
        assertTrue(mavic.verified && mavic.isDrone)
        assertEquals(9003, mavic.datalinkPort)
        assertFalse(mavic.tcpPoke)
    }
}
