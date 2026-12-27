package io.longday.openaction.ui.main

import io.longday.openaction.ble.Brand
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.core.CameraFile
import io.longday.openaction.net.ApJoiner.Failure
import io.longday.openaction.net.DownloadFailure
import io.longday.openaction.net.DownloadFailureReason
import io.longday.openaction.net.MediaDownloader
import io.longday.openaction.ui.main.OffloadState.JoinAction
import io.longday.openaction.net.BindFailure
import org.junit.Assert.*
import org.junit.Test

class OffloadStateTest {
    @Test fun missingBleReplyAfterDisconnectIsNotAnInvitationToReplaceCredentials() {
        with(OffloadState()) {
            brand = Brand.XTRA
            offloadMode = true
            val first = network
            assertTrue(awaitingCredentials(first))
            assertTrue(missingHandoffCredentials)
            offloadPass = "saved"
            assertFalse(missingHandoffCredentials)
            offloadTriggered = true
            assertFalse(awaitingCredentials(first))
            resetForTeardown()
            offloadMode = true
            assertFalse(awaitingCredentials(first))
            network.bound(network.begin())
            assertFalse(awaitingCredentials(network))
            assertTrue(xtraEstablished)
            brand = Brand.DJI
            modelId = CameraModel.ID_OSMO_NANO
            assertFalse(xtraEstablished)
        }
    }

    @Test fun initialJoinKeepsAndroidDiagnosticsAndOnlyFallsBackOnce() {
        with(OffloadState()) {
            model = CameraModel.DEFAULT.copy(wpa3 = true)
            fun fail(reason: Failure) = joinFailed(network.begin(), reason)
            assertEquals(JoinAction.EXIT, fail(Failure.CANCELLED))
            assertEquals(JoinAction.ABSENT, fail(Failure.NOT_FOUND))
            assertEquals(JoinAction.WPA2, fail(Failure.AUTHENTICATION))
            assertEquals(JoinAction.SECURITY, fail(Failure.UNKNOWN))
            model = CameraModel.DEFAULT.copy(wpa3 = false)
            assertEquals(JoinAction.AUTHENTICATION, fail(Failure.AUTHENTICATION))
            assertEquals(JoinAction.UNKNOWN, fail(Failure.UNKNOWN))
        }
    }

    @Test fun lostBindingCannotBecomeAPasswordFailureEvenBeforeTheManifestArrives() {
        with(OffloadState()) {
            brand = Brand.XTRA
            val initial = network.begin()
            assertTrue(network.bound(initial))
            assertTrue(network.disconnect(initial, ble = false))
            assertFalse(network.disconnect(initial, ble = false))
            for (failure in Failure.values()) {
                val next = checkNotNull(network.retry())
                assertNull(joinFailed(initial, failure))
                assertEquals(JoinAction.RECOVER, joinFailed(next, failure))
                assertNull(joinFailed(next, failure))
            }
            val retry = checkNotNull(network.retry())
            resetForTeardown()
            assertNull(joinFailed(retry, Failure.AUTHENTICATION))
            assertFalse(network.disconnect(retry, ble = true))
            assertNull(network.retry())
        }
    }

    @Test fun manualRecoveryKeepsOnlyEligibleWorkAndIgnoresRetiredCallbacks() {
        for (cancel in listOf(false, true)) for (bleFirst in listOf(false, true)) {
            val camera = CameraNetwork()
            val initial = camera.begin()
            camera.bound(initial)
            val selection = mapOf("item" to MediaDownloader.Job(CameraFile("clip.mp4", "")))
            val run = checkNotNull(camera.downloads.start(selection))
            if (!bleFirst) assertTrue(camera.disconnect(initial, ble = false))
            assertTrue(camera.disconnect(checkNotNull(camera.request), ble = true))
            assertFalse(camera.connected)
            assertFalse(camera.disconnect(initial, ble = false))
            run.record("item", MediaDownloader.Result.Failed(DownloadFailure(DownloadFailureReason.CONNECTION_LOST, "")))
            camera.downloads.finish(run)
            if (cancel) camera.downloads.cancel()
            val retry = checkNotNull(camera.retry())
            assertNull(camera.retry())
            assertFalse(camera.bleRestored(initial))
            assertFalse(camera.radioReady(retry, true))
            assertTrue(camera.bleRestored(retry))
            assertTrue(camera.radioReady(retry, true))
            assertTrue(camera.bound(retry))
            assertEquals(if (cancel) null else selection, camera.downloads.resume(selection)?.jobs)
            assertNull(camera.downloads.resume(selection))
        }
    }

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
