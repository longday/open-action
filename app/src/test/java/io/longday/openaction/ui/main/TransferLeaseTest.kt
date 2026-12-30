package io.longday.openaction.ui.main

import android.net.LinkProperties
import android.net.Network
import io.longday.openaction.camera.CameraSession
import io.longday.openaction.core.MediaSession
import io.longday.openaction.net.ApCallbacks
import io.longday.openaction.net.ApJoiner
import io.longday.openaction.net.BindFailure
import io.longday.openaction.net.ProcessBinding
import org.junit.Assert.*
import org.junit.Test

class TransferLeaseTest {
    private val network = CameraNetwork()
    private val request = network.begin().also { network.bound(it) }
    private var uiLosses = 0
    private var serviceLosses = 0
    private var releases = 0
    private val callbacks = ApCallbacks(object : ApJoiner.Listener {
        override fun onLog(s: String) { assertEquals("WiFi: onLost", s) }
        override fun onFailed(reason: String, failure: ApJoiner.Failure) = fail(reason)
        override fun onNetwork(network: Network, link: LinkProperties?, bindFailure: BindFailure?) =
            fail("Unexpected new binding")
        override fun onLost() { uiLosses++ }
    })
    private val link = object : MediaSession by CameraSession({ error(it) }) {
        override var handshakeOk = true
        var closes = 0
        override fun close() { closes++ }
    }.apply {
        onStatus = { fail("Stale status") }
        onFetchProgress = { fail("Stale progress") }
    }

    private fun detach(drone: Boolean = false) = detachCameraTransfer(network, drone, link, { lost ->
        check(callbacks.detach(lost))
        AutoCloseable {
            callbacks.close()
            releases++
        }
    }) { serviceLosses++ }

    @Test fun serviceReceivesLossOnceWithoutUiCallbacksOrRejoin() {
        val lease = checkNotNull(detach())
        network.close() // ordinary activity teardown
        assertNull(network.lost(request))
        assertNull(network.retry())
        assertNull(callbacks.listener)
        assertNull(link.onStatus)
        assertNull(link.onFetchProgress)
        assertEquals(0, link.closes)
        assertEquals(0, releases)
        assertFalse(callbacks.detach { fail("Replacement stole loss callback") })
        callbacks.lost()
        callbacks.lost()
        assertEquals(0, uiLosses)
        assertEquals(1, serviceLosses)
        lease.close()
        lease.close()
        assertEquals(1, link.closes)
        assertEquals(1, releases)
    }

    @Test fun keptConnectionReportsLossOnlyToTheNextScreen() {
        checkNotNull(detach())
        var losses = 0
        val next = object : ApJoiner.Listener {
            override fun onLog(s: String) = Unit
            override fun onFailed(reason: String, failure: ApJoiner.Failure) = fail(reason)
            override fun onNetwork(network: Network, link: LinkProperties?, bindFailure: BindFailure?) = fail("Unexpected new binding")
            override fun onLost() { losses++ }
        }
        assertTrue(callbacks.attach(next))
        assertFalse(callbacks.attach(next))
        callbacks.lost()
        assertEquals(1, losses)
        assertEquals(0, serviceLosses)
        assertEquals(0, uiLosses)
        assertFalse("A lost network must not be reused", callbacks.attach(next))
    }

    @Test fun closeBeforeQueuedLossRetiresBothListeners() {
        checkNotNull(detach()).close()
        callbacks.lost()
        assertEquals(0, uiLosses)
        assertEquals(0, serviceLosses)
        assertEquals(1, releases)
        assertEquals(1, link.closes)
    }

    @Test fun droneOrMissingBindingDoesNotChangeForegroundOwnership() {
        assertNull(detach(drone = true))
        assertNull(detachCameraTransfer(network, false, link, { null }) { fail() })
        link.handshakeOk = false
        assertNull(detach())
        assertNotNull(link.onStatus)
        assertSame(request, network.request)
        assertTrue(network.connected)
        link.handshakeOk = true
        assertNotNull(network.lost(request))
        assertNull(detach())
        callbacks.lost()
        assertEquals(1, uiLosses)
        assertEquals(0, serviceLosses)
    }

    @Test fun unrelatedStartupAndLateReleaseCannotRedirectSockets() {
        val binding = ProcessBinding()
        val original = Any()
        val replacement = Any()
        assertFalse(binding.bind(original) { false })
        assertFalse(binding.release(original))
        assertTrue(binding.bind(original) { true })
        assertFalse(binding.release(replacement))
        assertFalse(binding.bind(replacement) { error("rebound while retained") })
        assertTrue(binding.release(original))
        assertTrue(binding.bind(replacement) { true })
        assertFalse(binding.release(original))
        assertTrue(binding.owns(replacement))
    }
}
