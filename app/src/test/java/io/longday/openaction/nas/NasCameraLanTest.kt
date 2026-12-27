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
                    station = switches.last() == 1
                    result(byteArrayOf(0))
                }
                0xab -> {
                    assertTrue(station)
                    assertNull(decode(result(byteArrayOf(0))))
                    if (scanTimeout) delay(20_000)
                    DjiMessage(0x0207, 7, 0xac0740, byteArrayOf(0, 1, 0, 0, 7, 2, 1, 70, 1, 0, 42))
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

    @Test fun `owner can spend 100 seconds selecting a network before the separate join deadline`() {
        NasClock().run {
            lan.use({ delay(100_000); NasSelection(it.single(), password) }) { jobs++ }
        }
        assertEquals(1, jobs)
        assertEquals(1, joins)
        restored()
    }

    @Test fun `selection expiry restores AP without sending a password`() {
        val failure = assertThrows(NasWifiFailure::class.java) {
            NasClock().run {
                lan.use({ delay(111_000); NasSelection(it.single(), password) }) { jobs++ }
            }
        }
        assertEquals("selection timeout", failure.step)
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
        assertEquals(0, joins)
        assertEquals(0, jobs)
        restored()
    }

    @Test fun `refusal never falls back to another network`() {
        reply = byteArrayOf(3)
        assertEquals(3, assertThrows(NasWifiFailure::class.java) { runSession() }.code)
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
