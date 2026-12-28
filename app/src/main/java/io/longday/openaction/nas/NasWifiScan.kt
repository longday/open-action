package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.duml.OsmoCommands


/** The phone's own network first. Matching names suggest the same LAN, they do not prove it. */
internal fun List<NasWifiScan.Network>.phoneFirst(ssid: String?): List<NasWifiScan.Network> =
    sortedByDescending { it.ssid.decodeToString() == ssid }

/** One scan per paired station-mode connection. Discard this instance when the connection closes. */
internal class NasWifiScan(private val id: Int) {
    class Network(val ssid: ByteArray, val security: Int, val supported: Boolean, val signal: Int, val band: Int)

    sealed interface Outcome
    class Snapshot(val networks: List<Network>) : Outcome
    class Rejected(val code: Int) : Outcome
    data object Timeout : Outcome


    private var accepted = false
    private var finished = false

    fun request() = NasQuery.WIFI_SCAN.request(id)

    /** Only the first terminal event is delivered. ACK alone leaves the deadline armed. */
    fun accept(message: DjiMessage): Outcome? {
        if (finished) return null
        when (val reply = NasQuery.WIFI_SCAN.reply(message, id)) {
            is NasQuery.Rejected -> return finish(Rejected(reply.code))
            NasQuery.ScanAccepted -> accepted = true
            else -> if (accepted) snapshot(message)?.let { return finish(it) }
        }
        return null
    }

    fun timeout(): Outcome? = if (finished) null else finish(Timeout)

    private fun finish(outcome: Outcome): Outcome {
        finished = true
        return outcome
    }

    private fun snapshot(message: DjiMessage): Snapshot? {
        if (message.type != 0xAC0740) return null
        val p = message.payload
        // A new list starts at sequence 1, flag 0. Incremental updates are not a snapshot.
        if (p.size < 4 || (p[1].toInt() and 15) != 1 || p[2].toInt() != 0) return null
        val networks = mutableListOf<Network>()
        var offset = 4
        while (offset < p.size) {
            val size = p[offset].toInt() and 255
            if (size !in 7..38 || offset + size > p.size) return null
            networks += Network(
                p.copyOfRange(offset + 6, offset + size), p[offset + 1].toInt() and 255,
                p[offset + 2].toInt() != 0, p[offset + 3].toInt() and 255, p[offset + 4].toInt() and 255,
            )
            offset += size
        }
        return Snapshot(networks)
    }

    companion object {
        fun switchMode(mode: NasQuery.Mode, id: Int) = OsmoCommands.wifiQuery(
            0x48, byteArrayOf(if (mode == NasQuery.Mode.STATION) 1 else 0), id,
        )
    }
}
