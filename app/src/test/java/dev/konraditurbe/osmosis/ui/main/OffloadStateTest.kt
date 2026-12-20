package dev.konraditurbe.osmosis.ui.main

import dev.konraditurbe.osmosis.ble.Brand
import dev.konraditurbe.osmosis.ble.CameraModel
import dev.konraditurbe.osmosis.net.BindFailure
import org.junit.Assert.*
import org.junit.Test

class OffloadStateTest {
    @Test fun teardownClearsSessionButNotCameraOrJoinDiagnostics() {
        val camera = CameraModel.DEFAULT.copy(name = "Test camera")
        val failure = BindFailure(true, "bind failed")
        with(OffloadState()) {
            offloadMode = true; offloadTriggered = true; connecting = true
            val previous = network
            previous.bound(previous.begin())
            datalinkStarted = true
            lastPairStatus = 2; credsRequested = true; activateState = 0; reqSeen.add(42)
            offloadSsid = "camera"; offloadPass = "password"; brand = Brand.DJI
            model = camera; modelId = 24; address = "mac"
            wpa3FallbackDone = true; cameraBindFailure = failure; cameraUnreachable = true

            resetForTeardown()

            assertFalse(offloadMode)
            assertFalse(offloadTriggered)
            assertFalse(connecting)
            assertFalse(previous.connected)
            assertNotSame(previous, network)
            assertFalse(network.connected)
            assertFalse(datalinkStarted)
            assertEquals(-99, lastPairStatus)
            assertFalse(credsRequested)
            assertEquals(-1, activateState)
            assertTrue(reqSeen.isEmpty())
            assertEquals("camera", offloadSsid)
            assertEquals("password", offloadPass)
            assertEquals(Brand.DJI, brand)
            assertSame(camera, model)
            assertEquals(24, modelId)
            assertEquals("mac", address)
            assertTrue(wpa3FallbackDone)
            assertSame(failure, cameraBindFailure)
            assertTrue(cameraUnreachable)
        }
    }

    @Test fun activationStates() {
        val state = OffloadState()
        for ((code, label) in mapOf(0 to "not activated", 1 to "activated", 2 to "uninitialized",
            3 to "factory activated", 0xFFFE to "not supported", 9 to "unknown (9)")) {
            state.activateState = code
            assertEquals(label, state.activateStateName(code))
            assertEquals(code == 0 || code == 2, state.saysNotActivated())
        }
    }
}
