package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.duml.OsmoCommands
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A scan ACK is not a network list; transfer status is not a delivery receipt. */
internal enum class NasQuery(private val set: Int, private val command: Int) {
    WIFI_MODE(7, 0x39), WIFI_SCAN(7, 0xAB), TRANSFER_STATUS(0, 0x2B);

    fun request(id: Int): ByteArray = when (this) {
        WIFI_MODE -> OsmoCommands.wifiQuery(command, byteArrayOf(0), id)
        WIFI_SCAN -> OsmoCommands.command(set, command, target = 0x1B02, id = id)
        TRANSFER_STATUS -> OsmoCommands.sessionPing(OsmoCommands.SESSION_KEEPALIVE, id)
    }

    sealed interface Reply
    enum class Mode : Reply { AP, STATION }
    data object ScanAccepted : Reply
    data class Status(val version: Int, val stateBit: Boolean) : Reply
    data class Rejected(val code: Int) : Reply

    /** Ignore other transactions and incomplete replies; the session owns the deadline. */
    fun reply(message: DjiMessage, expectedId: Int): Reply? {
        if (message.id != expectedId || message.flags != 0xC0 || message.cmdSet != set || message.cmdId != command) return null
        val body = message.payload
        if (body.isEmpty()) return null
        val result = body[0].toInt() and 0xFF
        if (result != 0) return Rejected(result)
        return when (this) {
            WIFI_MODE -> when (body.getOrNull(1)?.toInt()) {
                0 -> Mode.AP
                1 -> Mode.STATION
                else -> null
            }
            WIFI_SCAN -> if (body.size == 1) ScanAccepted else null
            TRANSFER_STATUS -> {
                if (body.size < 5) return null
                val word = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).getInt(1)
                Status(word and Int.MAX_VALUE, word < 0)
            }
        }
    }
}
