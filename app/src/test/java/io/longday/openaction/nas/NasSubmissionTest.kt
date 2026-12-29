package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Test

/** Sanitized transcript from Action 6, issue #15. No account or media identifiers. */
class NasSubmissionTest {
    private val destination = NasDestination("192.0.2.100", "oatestuser", "a".repeat(32))
    private val commands = mutableListOf<DjiMessage>()
    private var refuseControl = false
    private var lostFinal = false
    private var blockLimit = 980
    private val radio = object : NasRadio {
        override var disconnected = false
        override fun close() = Unit
        override suspend fun <T : Any> exchange(frame: ByteArray, decode: (DjiMessage) -> T?): T {
            val request = DjiMessage.fromBytes(frame)
            assertEquals(0xF002, request.target)
            commands.add(request)
            val id = request.id
            val ack = request.type or 0x80
            fun reply(seq: Int, vararg data: Byte) = DjiMessage(0x02F0, seq, ack, data)
            assertNull(decode(reply(id - 1, 0)))
            assertNull(decode(DjiMessage(0x0207, id, ack, byteArrayOf(0))))
            val result = when {
                request.cmdId == 0x2B -> {
                    assertNull(decode(reply(id, 0, 1)))
                    reply(id, if (refuseControl) -32 else 0)
                }
                request.payload[0] == 1.toByte() -> {
                    assertNull(decode(reply(id, 0)))
                    reply(id, 0, blockLimit.toByte(), (blockLimit shr 8).toByte(), -120, 19, 1, 1)
                }
                request.payload[0] == 4.toByte() -> {
                    assertNull(decode(reply(31, 0, 1, 0, 0, 0)))
                    reply(32, 0, 0, 0, 0, 0)
                }
                else -> {
                    assertNull(decode(reply(33, 0, 0, 0, 0, 0)))
                    if (lostFinal) awaitCancellation()
                    reply(id, 0)
                }
            }
            return checkNotNull(decode(result))
        }
    }
    private val submission = NasSubmission(radio)
    private fun configure() = NasClock().run { submission.configure(destination) }

    @Test fun backupTurnsOnOnlyAfterTheVerifiedDestination() {
        configure()
        assertEquals(4, commands.size)
        val data = commands[1].payload.copyOfRange(5, commands[1].payload.size)
        assertEquals(143, data.size)
        assertTrue(String(data).startsWith("[smb]\ntype = smb\nhost = 192.0.2.100\ndisk = ActionDrop\nuser = oatestuser\npass = "))
        val name = "rclone.conf"
        assertEquals(0x2A0040, commands[0].type)
        assertArrayEquals(byteArrayOf(1, data.size.toByte(), (data.size shr 8).toByte(), 0, 0,
            (name.length + 1).toByte()) + name.toByteArray() + byteArrayOf(0, 5, 1, 1), commands[0].payload)
        assertArrayEquals(byteArrayOf(4, 0, 0, 0, 0), commands[1].payload.copyOf(5))
        assertArrayEquals(byteArrayOf(3) + MessageDigest.getInstance("MD5").digest(data), commands[2].payload)
        assertEquals(0x2B0040, commands[3].type)
        assertArrayEquals(byteArrayOf(3, 1), commands[3].payload)
        assertThrows(IllegalStateException::class.java) { configure() }
        assertEquals(4, commands.size)
    }

    @Test fun duplicateBlockReceiptCannotReplaceMissingVerification() {
        lostFinal = true
        assertThrows(NasWifiFailure::class.java) { configure() }
        assertEquals(3, commands.size)
    }

    @Test fun negotiatedLimitCannotBeExceeded() {
        blockLimit = 142
        assertThrows(NasWifiFailure::class.java) { configure() }
        assertEquals(1, commands.size)
    }

    private fun assertCleared() {
        val end = commands.takeLast(4)
        assertArrayEquals(byteArrayOf(3, 0), end[0].payload)
        assertEquals("rclone.conf", String(end[1].payload, 6, 11))
        assertArrayEquals(byteArrayOf(4, 0, 0, 0, 0, 32), end[2].payload)
        assertEquals(3, end[3].payload.first().toInt())
    }

    @Test fun unusedSessionLeavesTheCameraAlone() {
        NasClock().run { submission.use({ error("unexpected reconnect") }) { Unit } }
        assertTrue(commands.isEmpty())
    }

    @Test fun stoppingAfterTheLinkWasReleasedReconnectsToTurnBackupOff() {
        var reopened = 0
        assertThrows(CancellationException::class.java) {
            NasClock().run {
                submission.use({ reopened++; radio }) {
                    it.configure(destination)
                    radio.disconnected = true
                    throw CancellationException()
                }
            }
        }
        assertEquals(1, reopened)
        assertEquals(8, commands.size)
        assertCleared()
    }

    @Test fun refusedCommandStillErasesTheProfileAndReportsTheCamera() {
        refuseControl = true
        val failure = assertThrows(NasWifiFailure::class.java) {
            NasClock().run { submission.use({ error("unexpected reconnect") }) { it.configure(destination) } }
        }
        assertEquals(224, failure.code)
        assertEquals(NasFailure.CLEANUP, failure.failure)
        assertEquals(8, commands.size)
        assertCleared()
    }

    @Test fun unreachableCameraIsReportedAsNotRestored() {
        val failure = assertThrows(NasWifiFailure::class.java) {
            NasClock().run {
                submission.use({ throw NasWifiFailure("pairing timeout") }) {
                    it.configure(destination)
                    radio.disconnected = true
                }
            }
        }
        assertEquals(NasFailure.CLEANUP, failure.failure)
    }
}
