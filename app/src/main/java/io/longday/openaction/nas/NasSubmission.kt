package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.duml.OsmoCommands
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Action 6, one confirmed job on a fresh paired radio. Acceptance is not file delivery. */
internal class NasSubmission(private val radio: NasRadio) {
    private var sequence = 0x9020
    private var profileWritten = false

    /** The receiver closes before this scope exits. Clear our profile before restoring AP mode. */
    suspend fun <T> use(reconnect: suspend () -> NasRadio, deliver: suspend (NasSubmission) -> T): T {
        try {
            return deliver(this)
        } finally {
            if (profileWritten) withContext(NonCancellable) {
                withTimeoutOrNull(30_000) {
                    if (radio.disconnected) {
                        reconnect().use { NasSubmission(it).erase() }
                    } else erase()
                } ?: throw NasWifiFailure("NAS cleanup timeout")
            }
        }
    }

    // Action 6: Mimo Exit sends one ASCII space, not an empty file or a zero byte.
    private suspend fun erase() = file("rclone.conf", byteArrayOf(0x20))

    /** Provision only. Never create a job or start a transfer here. */
    suspend fun configure(destination: NasDestination) {
        check(sequence == 0x9020)
        val profile = destination.profile()
        try {
            require(profile.size in 1..MAX_BODY)
            file("rclone.conf", profile)
            control(3, 0) // Auto Backup off, before any selected-file request.
        } finally {
            profile.fill(0)
        }
    }

    /**
     * Validate the selected pair before changing the camera. Never replay an ambiguous job.
     * [confirm] runs once the camera is fully set up and throws to leave without sending a job.
     */
    suspend fun submit(destination: NasDestination, selection: NasJob, confirm: suspend () -> Unit) {
        val job = selection.encode()
        try {
            if (job.size > MAX_BODY) throw NasWifiFailure("NAS job too large")
            withTimeout(60_000) { configure(destination) }
            confirm()
            withTimeout(60_000) {
                file("send_file.json", job)
                control(0, 1)
            }
        } finally {
            job.fill(0)
        }
    }

    private companion object {
        // Single block only: a 512-byte GATT attribute minus DUML and block headers.
        const val MAX_BODY = 512 - 13 - 5
    }

    private suspend fun file(name: String, data: ByteArray) {
        val header = ByteBuffer.allocate(10 + name.length).order(ByteOrder.LITTLE_ENDIAN)
            .put(1).putInt(data.size).put((name.length + 1).toByte()).put(name.toByteArray())
            .put(0).put(5).put(1).put(1).array()
        val reply = send(0x2A, header, 7)
        val limit = ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN).getShort(1).toInt() and 0xffff
        if (data.size > limit) throw NasWifiFailure("NAS block size")
        val block = ByteArray(5 + data.size)
        block[0] = 4
        data.copyInto(block, 5)
        // A lost data ACK does not imply the camera discarded the profile.
        if (name == "rclone.conf" && data.size > 1) profileWritten = true
        send(0x2A, block, 5)
        // Protocol checksum, not authentication. Only the final one-byte reply confirms it.
        val finish = ByteArray(17)
        finish[0] = 3
        MessageDigest.getInstance("MD5").apply { update(data) }.digest(finish, 1, 16)
        send(0x2A, finish, 1)
    }

    private suspend fun control(op: Byte, value: Byte) {
        send(0x2B, byteArrayOf(op, value), 1)
    }

    private suspend fun send(command: Int, body: ByteArray, length: Int): ByteArray {
        val id = sequence++
        val frame = OsmoCommands.command(0, command, body, OsmoCommands.TARGET_APP_TO_SESSION, id)
        body.fill(0)
        try {
            val result = withTimeoutOrNull(5000) {
                radio.exchange(frame) { msg -> response(msg, command, id, length) }
            } ?: throw NasWifiFailure("NAS acknowledgement timeout")
            val code = result[0].toInt() and 255
            if (code != 0) throw NasWifiFailure("NAS rejected", code)
            return result
        } finally {
            frame.fill(0)
        }
    }

    private fun response(msg: DjiMessage, command: Int, id: Int, length: Int): ByteArray? {
        if (msg.target != 0x02F0 || msg.type != (command shl 16 or 0xC0)) return null
        val reply = msg.payload
        if (reply.isEmpty()) return null
        // Camera-originated block receipts use their own sequence number. The camera also
        // repeats the receipt during verification; never accept it as the final ACK.
        if (length == 5 && reply.size == 5 && (1..4).all { reply[it] == 0.toByte() }) return reply
        if (msg.id != id) return null
        return reply.takeIf { it[0] != 0.toByte() || (length != 5 && it.size == length) }
    }
}
