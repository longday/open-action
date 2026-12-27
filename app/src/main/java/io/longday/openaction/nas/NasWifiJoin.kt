package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.duml.OsmoCommands

/** A one-shot explicit join. Never ask the camera to pick a saved network. */
internal class NasWifiJoin(private val snapshot: NasWifiScan.Snapshot, private val id: Int) {
    sealed interface Outcome
    data object Accepted : Outcome
    class Rejected(val code: Int) : Outcome
    data class Unexpected(val status: Int?, val detail: Int?, val size: Int) : Outcome
    data object Timeout : Outcome

    private var sent = false
    private var finished = false

    fun request(network: NasWifiScan.Network, password: ByteArray): ByteArray {
        check(!sent && !finished)
        require(network in snapshot.networks && network.supported)
        val ssid = network.ssid
        require(ssid.size in 1..32 && password.size <= 255)
        val body = ByteArray(2 + ssid.size + password.size)
        body[0] = ssid.size.toByte()
        ssid.copyInto(body, 1)
        body[ssid.size + 1] = password.size.toByte()
        password.copyInto(body, ssid.size + 2)
        sent = true
        return OsmoCommands.wifiQuery(0x47, body, id)
    }

    /** Acceptance is not proof of LAN reachability. An absent reply is not a password error. */
    fun reply(message: DjiMessage): Outcome? {
        if (!sent || finished || message.id != id || message.type != 0x4707C0) return null
        val bytes = message.payload
        val status = bytes.getOrNull(0)?.toInt()?.and(255)
        val detail = bytes.getOrNull(1)?.toInt()?.and(255)
        finished = true
        return when {
            status != null && status != 0 -> Rejected(status)
            status == 0 && detail == 0 && bytes.size == 2 -> Accepted
            else -> Unexpected(status, detail, bytes.size)
        }
    }

    fun timeout(): Outcome? {
        if (!sent || finished) return null
        finished = true
        return Timeout
    }
}
