package dev.konraditurbe.osmosis.ui.main

import dev.konraditurbe.osmosis.R
import org.junit.Assert.*
import org.junit.Test

class CameraNetworkTest {
    @Test fun waitForRadioConsumesOneEnableAndIgnoresLateEvents() {
        val link = CameraNetwork()
        val initial = link.begin()
        link.bound(initial)
        val first = checkNotNull(link.lost(initial))
        assertFalse(link.radioReady(first, enabled = false))
        assertEquals(CameraNetwork.Status.RECONNECTING, link.status)
        assertTrue(link.radioReady(first, enabled = true))
        assertFalse(link.radioReady(first, enabled = true))
        assertFalse(link.radioTimeout(first))
        assertTrue(link.bound(first))
        val second = checkNotNull(link.lost(first))
        assertFalse(link.radioReady(first, enabled = true))
        assertTrue(link.radioTimeout(second))
        assertEquals(CameraNetwork.Status.DISCONNECTED, link.status)
        assertFalse(link.radioReady(second, enabled = true))
        val retry = checkNotNull(link.retry())
        assertFalse(link.radioTimeout(second))
        link.close()
        assertFalse(link.radioReady(retry, enabled = true))
        assertFalse(link.radioTimeout(retry))
    }

    @Test fun lossDuringHandshakeCannotPublishOldBinding() {
        val link = CameraNetwork()
        val original = link.begin()
        link.bound(original)
        val restoring = checkNotNull(link.lost(original))
        assertTrue(link.radioReady(restoring, enabled = true))
        val replacement = checkNotNull(link.lost(restoring))
        assertFalse(link.bound(restoring))
        assertFalse(link.failed(restoring))
        assertFalse(link.connected)
        assertTrue(link.radioReady(replacement, enabled = true))
        assertTrue(link.bound(replacement))
    }
    @Test fun recreatingGalleryStatusDuringFailedRecoveryNeverUsesConnectedLabel() {
        val camera = CameraNetwork()
        val request = camera.begin()
        camera.bound(request)
        assertEquals(R.string.connected_wifi, camera.galleryLabel)
        val recovery = checkNotNull(camera.lost(request))
        assertEquals(R.string.camera_wifi_reconnecting, camera.galleryLabel)
        camera.failed(recovery)
        assertEquals(R.string.camera_wifi_disconnected, camera.galleryLabel)
        camera.bound(recovery)
        assertEquals(R.string.camera_wifi_disconnected, camera.galleryLabel)
        camera.bound(checkNotNull(camera.retry()))
        assertEquals(R.string.connected_wifi, camera.galleryLabel)
    }

    @Test fun onlyCurrentBindingRestoresGalleryAfterLossOrRotation() {
        val link = CameraNetwork()
        val first = link.begin()
        assertTrue(link.bound(first))
        assertEquals(CameraNetwork.Status.CONNECTED, link.status)
        val second = checkNotNull(link.lost(first))
        assertEquals(CameraNetwork.Status.RECONNECTING, link.status)
        assertNull(link.lost(first))
        assertFalse(link.bound(first))
        assertTrue(link.failed(second))
        assertEquals(CameraNetwork.Status.DISCONNECTED, link.status)
        assertFalse(link.bound(second))
        val third = checkNotNull(link.retry())
        assertTrue(link.bound(third))
        assertFalse(link.failed(second))
        assertNull(link.lost(first))
        assertEquals(CameraNetwork.Status.CONNECTED, link.status)
        link.close()
        assertFalse(link.bound(third))
        assertNull(link.lost(third))
        assertNull(link.retry())
    }

    @Test fun rejoinBudgetDoesNotResetAfterSuccessfulBind() {
        val link = CameraNetwork()
        var request = link.begin()
        repeat(3) {
            assertTrue(link.bound(request))
            request = checkNotNull(link.lost(request))
        }
        assertTrue(link.bound(request))
        assertNull(link.lost(request))
        assertEquals(CameraNetwork.Status.DISCONNECTED, link.status)
        assertTrue(link.bound(checkNotNull(link.retry())))
    }
}
