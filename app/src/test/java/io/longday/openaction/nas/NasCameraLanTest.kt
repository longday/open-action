package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NasCameraLanTest {
    private val switches = mutableListOf<Int>()
    private var station = false
    private var connections = 0
    private var closed = 0
    private var joins = 0
    private var jobs = 0
    private var lostAtJoin = false
    private var reply = byteArrayOf(0, 0)
    private var scanTimeout = false
    private var loseStation = false
    private var supported: Byte = 1
    private enum class ApFault { REFUSED, LOST_REPLY, DROPPED, UNAVAILABLE }
    private var fault: ApFault? = null
    private val restoreIds = mutableSetOf<Int>()
    private val password = byteArrayOf(1, 2)

    private inner class Link(val lost: () -> Unit) : NasRadio {
        override var disconnected = false
        private var stopped = false
        override fun close() {
            if (!stopped) closed++
            stopped = true
        }

        override suspend fun <T : Any> exchange(frame: ByteArray, decode: (DjiMessage) -> T?): T {
            check(!stopped && !disconnected)
            val msg = DjiMessage.fromBytes(frame)
            fun result(bytes: ByteArray) = DjiMessage(0x0207, msg.id, msg.type or 0x80, bytes)
            val answer = when (msg.cmdId) {
                0x39 -> result(byteArrayOf(0, if (station) 1 else 0))
                0x48 -> {
                    switches += msg.payload.single().toInt()
                    if (switches.last() == 0) {
                        check(restoreIds.add(msg.id))
                        if (restoreIds.size == 1 || fault == ApFault.UNAVAILABLE) {
                            when (fault) {
                                ApFault.REFUSED, ApFault.UNAVAILABLE -> throw NasWifiFailure("BLE write")
                                ApFault.LOST_REPLY -> delay(4000)
                                ApFault.DROPPED -> {
                                    disconnected = true
                                    lost()
                                    throw NasWifiFailure("BLE disconnected")
                                }
                                null -> Unit
                            }
                        }
                    }
                    station = switches.last() == 1
                    result(byteArrayOf(0))
                }
                0xab -> {
                    assertTrue(station)
                    assertNull(decode(result(byteArrayOf(0))))
                    if (scanTimeout) delay(20_000)
                    DjiMessage(0x0207, 7, 0xac0740, byteArrayOf(0, 1, 0, 0, 7, 2, supported, 70, 1, 0, 42))
                }
                0x47 -> {
                    joins++
                    assertArrayEquals(byteArrayOf(1, 42, 2, 1, 2), msg.payload)
                    if (lostAtJoin) {
                        disconnected = true
                        lost()
                        throw NasLinkLost()
                    }
                    if (loseStation) station = false
                    result(reply)
                }
                else -> error("unexpected camera command")
            }
            return checkNotNull(decode(answer))
        }
    }

    private val lan = NasCameraLan(connect = { connections++; Link(it) }, settle = {})
    private fun runSession(cancel: Boolean = false) = runBlocking {
        lan.use({ if (cancel) null else NasSelection(it.single(), password) }) {
            assertTrue(station)
            jobs++
        }
    }

    private fun restored() {
        assertEquals(listOf(1, 0), switches)
        assertFalse(station)
        assertEquals(connections, closed)
    }

    @Test fun `owner can spend minutes selecting a network before the separate join deadline`() {
        NasClock().run {
            lan.use({ delay(290_000); NasSelection(it.single(), password) }) { jobs++ }
        }
        assertEquals(1, jobs)
        assertEquals(1, joins)
        restored()
    }

    @Test fun `selection expiry restores AP without sending a password`() {
        val failure = assertThrows(NasWifiFailure::class.java) {
            NasClock().run {
                lan.use({ delay(301_000); NasSelection(it.single(), password) }) { jobs++ }
            }
        }
        assertEquals("selection timeout", failure.step)
        assertEquals(NasTransferService.Failure.EXPIRED, failure.failure)
        assertEquals(0, jobs)
        assertEquals(0, joins)
        restored()
    }

    @Test fun `receiver runs only in confirmed station mode and AP returns after delivery`() {
        runSession()
        assertEquals(1, joins)
        assertEquals(1, jobs)
        assertArrayEquals(ByteArray(2), password)
        restored()
    }

    @Test fun `cancel before selection restores AP without submitting credentials`() {
        assertThrows(CancellationException::class.java) { runSession(cancel = true) }
        assertEquals(0, joins)
        assertEquals(0, jobs)
        restored()
    }

    @Test fun `accepted scan without list restores AP without any job`() {
        scanTimeout = true
        val failure = assertThrows(NasWifiFailure::class.java) {
            NasClock().run { lan.use({ NasSelection(it.single(), password) }) { jobs++ } }
        }
        assertEquals("scan timeout", failure.step)
        assertEquals(NasTransferService.Failure.SCAN, failure.failure)
        assertEquals(0, joins)
        assertEquals(0, jobs)
        restored()
    }

    @Test fun `scan without a usable network restores AP without asking the owner`() {
        supported = 0
        val failure = assertThrows(NasWifiFailure::class.java) {
            NasClock().run { lan.use({ error("nothing to choose") }) { jobs++ } }
        }
        assertEquals(NasTransferService.Failure.SCAN, failure.failure)
        assertEquals(0, joins)
        assertEquals(0, jobs)
        restored()
    }

    @Test fun `refusal never falls back to another network`() {
        reply = byteArrayOf(3)
        val failure = assertThrows(NasWifiFailure::class.java) { runSession() }
        assertEquals(3, failure.code)
        assertEquals(NasTransferService.Failure.JOIN, failure.failure)
        assertEquals(1, joins)
        assertEquals(0, jobs)
        restored()
    }

    @Test fun `accepted join followed by lost station mode blocks submission`() {
        loseStation = true
        assertEquals("station lost", assertThrows(NasWifiFailure::class.java) { runSession() }.step)
        assertEquals(0, jobs)
        restored()
    }

    @Test fun `BLE loss reconnects solely to restore AP and never repeats join`() {
        lostAtJoin = true
        assertThrows(CancellationException::class.java) { runSession() }
        assertEquals(2, connections)
        assertEquals(1, joins)
        assertEquals(0, jobs)
        restored()
    }

    private fun recoverAfter(problem: ApFault) {
        fault = problem
        NasClock().run { lan.use({ NasSelection(it.single(), password) }) { jobs++ } }
        assertFalse(station)
        assertEquals(2, restoreIds.size)
        assertEquals(1, joins)
        assertEquals(1, jobs)
        assertEquals(connections, closed)
    }

    @Test fun `refused AP write retries only restoration with a fresh id`() = recoverAfter(ApFault.REFUSED)

    @Test fun `missing AP reply and unchanged mode retry within recovery deadline`() = recoverAfter(ApFault.LOST_REPLY)

    @Test fun `disconnect during AP restoration reconnects without repeating the job`() {
        // Losing the original connection cancels its owner, not the recovery scope.
        fault = ApFault.DROPPED
        assertThrows(NasLinkLost::class.java) {
            NasClock().run { lan.use({ NasSelection(it.single(), password) }) { jobs++ } }
        }
        assertFalse(station)
        assertEquals(2, connections)
        assertEquals(connections, closed)
        assertEquals(2, restoreIds.size)
        assertEquals(1, joins)
        assertEquals(1, jobs)
    }

    @Test fun `unavailable AP terminates recovery and closes the link`() {
        fault = ApFault.UNAVAILABLE
        val failure = assertThrows(NasWifiFailure::class.java) {
            NasClock().run { lan.use({ NasSelection(it.single(), password) }) { jobs++ } }
        }
        assertEquals("AP recovery timeout", failure.step)
        assertTrue(restoreIds.size > 1)
        assertEquals(connections, closed)
        assertEquals(1, joins)
        assertEquals(1, jobs)
    }

    @Test fun `receiver bind failure closes station without sending a camera job`() {
        val error = runBlocking {
            lan.use({ NasSelection(it.single(), password) }) {
                withNasReceiver(
                    start = { throw IOException("bind failed") },
                    submit = { jobs++; true },
                    collect = { error("cannot collect without receiver") },
                )
            }
        }
        assertEquals(NasTransferService.Failure.RECEIVER, error)
        assertEquals(0, jobs)
        restored()
    }
}
