package io.longday.openaction.nas

import io.longday.openaction.core.CameraFile
import io.longday.openaction.duml.DjiMessage
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Test

/** Sanitized single-clip transcript from Action 6, issue #15. No account or media identifiers. */
class NasSubmissionTest {
    private val destination = NasDestination("192.0.2.100", "oatestuser", "a".repeat(32))
    private fun selected(name: String): NasJob {
        val stem = "DCIM/DJI_001/DJI_$name"
        val file = CameraFile("$stem.MP4", "", proxyPath = "$stem.LRF")
        return NasJob(NasOriginal(file, 90_244_458), 4_932_816)
    }
    private val job = selected("20250101000000_0001_D")
    private val commands = mutableListOf<DjiMessage>()
    private var refuseOff = false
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
                    reply(id, if (refuseOff) -32 else 0)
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
    private var confirmations = 0
    private fun submit() = NasClock().run { submission.submit(destination, job) { confirmations++ } }

    @Test fun oneSelectionSendsOneVerifiedJobAfterBackupIsDisabled() {
        val originalJob = job.encode()
        submit()
        assertEquals(8, commands.size)
        for ((i, name) in listOf("rclone.conf", "send_file.json").withIndex()) {
            val start = i * 4
            val data = commands[start + 1].payload.copyOfRange(5, commands[start + 1].payload.size)
            if (i == 0) {
                assertEquals(143, data.size)
                assertTrue(String(data).startsWith("[smb]\ntype = smb\nhost = 192.0.2.100\ndisk = ActionDrop\nuser = oatestuser\npass = "))
            } else assertArrayEquals(originalJob, data)
            val header = commands[start].payload
            assertEquals(0x2A0040, commands[start].type)
            assertArrayEquals(byteArrayOf(1, data.size.toByte(), (data.size shr 8).toByte(), 0, 0,
                (name.length + 1).toByte()) + name.toByteArray() + byteArrayOf(0, 5, 1, 1), header)
            assertArrayEquals(byteArrayOf(4, 0, 0, 0, 0), commands[start + 1].payload.copyOf(5))
            assertArrayEquals(byteArrayOf(3) + MessageDigest.getInstance("MD5").digest(data), commands[start + 2].payload)
            assertEquals(0x2B0040, commands[start + 3].type)
        }
        assertArrayEquals(byteArrayOf(3, 0), commands[3].payload)
        assertArrayEquals(byteArrayOf(0, 1), commands[7].payload)
        assertEquals(1, confirmations)
        assertThrows(IllegalStateException::class.java) { submit() }
        assertEquals(8, commands.size)
        assertEquals(1, confirmations)
    }

    @Test fun jobWaitsForConfirmationLongerThanCameraDeadlines() {
        NasClock().run {
            submission.submit(destination, job) {
                assertEquals(4, commands.size)
                assertArrayEquals(byteArrayOf(3, 0), commands.last().payload)
                delay(200_000)
                assertEquals(4, commands.size)
            }
        }
        assertEquals(8, commands.size)
    }

    @Test fun declineAfterSetupErasesProfileWithoutSendingJob() {
        assertThrows(CancellationException::class.java) {
            NasClock().run {
                submission.use({ error("unexpected reconnect") }) {
                    it.submit(destination, job) { throw CancellationException() }
                }
            }
        }
        assertEquals(7, commands.size)
        assertErase()
    }

    @Test fun setupAloneCannotStartAnUpload() {
        NasClock().run { submission.configure(destination) }
        assertEquals(4, commands.size)
        assertEquals("rclone.conf", String(commands.first().payload, 6, 11))
        assertEquals(0x2B0040, commands.last().type)
        assertArrayEquals(byteArrayOf(3, 0), commands.last().payload)
        assertThrows(IllegalStateException::class.java) { submit() }
        assertEquals(4, commands.size)
    }

    @Test fun refusedBackupDisableNeverSendsJob() {
        refuseOff = true
        val failure = assertThrows(NasWifiFailure::class.java) { submit() }
        assertEquals(224, failure.code)
        assertEquals(0, confirmations)
        assertEquals(4, commands.size)
        assertArrayEquals(byteArrayOf(3, 0), commands.last().payload)
    }

    @Test fun duplicateBlockReceiptCannotReplaceMissingVerification() {
        lostFinal = true
        assertThrows(NasWifiFailure::class.java) { submit() }
        assertThrows(IllegalStateException::class.java) { submit() }
        assertEquals(3, commands.size)
    }

    private fun assertErase() {
        val end = commands.takeLast(3)
        assertEquals("rclone.conf", String(end[0].payload, 6, 11))
        assertArrayEquals(byteArrayOf(4, 0, 0, 0, 0, 32), end[1].payload)
        assertEquals(3, end[2].payload.first().toInt())
    }

    @Test fun clearOnlyAfterDeliveryAndNeverOnAnUnusedSession() {
        NasClock().run { submission.use({ error("unexpected reconnect") }) { Unit } }
        assertTrue(commands.isEmpty())
        NasClock().run {
            submission.use({ error("unexpected reconnect") }) {
                it.submit(destination, job) {}
                assertEquals(8, commands.size)
            }
        }
        assertEquals(11, commands.size)
        assertErase()
    }

    @Test fun refusalClearsProfileWithoutStartingJob() {
        refuseOff = true
        val failure = assertThrows(NasWifiFailure::class.java) {
            NasClock().run { submission.use({ error("unexpected reconnect") }) { it.submit(destination, job) {} } }
        }
        assertEquals(224, failure.code)
        assertEquals(7, commands.size)
        assertErase()
    }

    @Test fun cancellationAfterLinkLossReopensOnlyToClear() {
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
        assertEquals(7, commands.size)
        assertErase()
    }

    @Test fun negotiatedLimitCannotBeExceeded() {
        blockLimit = 142
        assertThrows(NasWifiFailure::class.java) { submit() }
        assertEquals(1, commands.size)
    }

    @Test fun rejectUnverifiedSplitJobBeforeChangingProfile() {
        assertThrows(NasWifiFailure::class.java) {
            NasClock().run { submission.submit(destination, selected("A".repeat(100))) {} }
        }
        assertTrue(commands.isEmpty())
    }
}
