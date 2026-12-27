package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal interface NasRadio : Closeable {
    val disconnected: Boolean
    suspend fun <T : Any> exchange(frame: ByteArray, decode: (DjiMessage) -> T?): T
}

internal class NasLinkLost : CancellationException()
internal class NasSelection(val entry: NasWifiScan.Network, val password: ByteArray)
internal class NasWifiFailure(val step: String, val code: Int? = null) : IOException(step)

/** A fresh paired connection owns one scan and stays alive until the receiver closes. */
internal class NasCameraLan(
    private val connect: suspend (() -> Unit) -> NasRadio,
    private val settle: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun <T> use(
        choose: suspend (List<NasWifiScan.Network>) -> NasSelection?,
        deliver: suspend (NasRadio) -> T,
    ): T = coroutineScope {
        val owner = currentCoroutineContext().job
        val radio = connect { owner.cancel(NasLinkLost()) }
        try {
            if (radio.mode(0x8039) != NasQuery.Mode.AP) throw NasWifiFailure("initial mode")
            // The command can take effect even if the reply is lost.
            try {
                bounded(60_000, "selection") {
                    radio.switch(NasQuery.Mode.STATION, 0x8048)
                    settle(1900)
                    if (radio.mode(0x8139) != NasQuery.Mode.STATION) throw NasWifiFailure("station mode")
                    settle(460)
                    val scan = NasWifiScan(0x80ab)
                    val snapshot = when (val result = bounded(18_500, "scan timeout") {
                        radio.exchange(scan.request(), scan::accept)
                    }) {
                        is NasWifiScan.Snapshot -> result
                        is NasWifiScan.Rejected -> throw NasWifiFailure("scan rejected", result.code)
                        NasWifiScan.Timeout -> throw NasWifiFailure("scan timeout")
                    }
                    val selected = choose(snapshot.networks.filter { it.supported && it.ssid.isNotEmpty() })
                        ?: throw CancellationException("Network selection cancelled")
                    val join = NasWifiJoin(snapshot, 0x8047)
                    val frame = try {
                        currentCoroutineContext().ensureActive()
                        if (selected.entry !in snapshot.networks || !selected.entry.supported ||
                            selected.entry.ssid.isEmpty() || selected.password.size > 255
                        ) throw NasWifiFailure("invalid selection")
                        join.request(selected.entry, selected.password)
                    } finally {
                        selected.password.fill(0)
                    }
                    when (val result = bounded(21_500, "join timeout") { radio.exchange(frame, join::reply) }) {
                        NasWifiJoin.Accepted -> Unit
                        is NasWifiJoin.Rejected -> throw NasWifiFailure("join rejected", result.code)
                        is NasWifiJoin.Unexpected -> throw NasWifiFailure("unexpected join reply", result.status)
                        NasWifiJoin.Timeout -> throw NasWifiFailure("join timeout")
                    }
                    if (radio.mode(0x8439) != NasQuery.Mode.STATION) throw NasWifiFailure("station lost")
                }
                currentCoroutineContext().ensureActive()
                deliver(radio)
            } finally {
                withContext(NonCancellable) {
                    bounded(24_000, "AP recovery timeout") {
                        if (radio.disconnected) {
                            radio.close()
                            connect {}.use { it.restore() }
                        } else radio.restore()
                    }
                }
            }
        } finally {
            radio.close()
        }
    }

    private suspend fun NasRadio.mode(id: Int) = bounded(3500, "mode timeout") {
        exchange(NasQuery.WIFI_MODE.request(id)) { NasQuery.WIFI_MODE.reply(it, id) }
    }

    private suspend fun NasRadio.switch(mode: NasQuery.Mode, id: Int) {
        val code = bounded(3500, "switch timeout") {
            exchange(NasWifiScan.switchMode(mode, id)) {
                if (it.type == 0x4807c0 && it.id == id) it.payload.firstOrNull()?.toInt()?.and(255) else null
            }
        }
        if (code != 0) throw NasWifiFailure("switch rejected", code)
    }

    private suspend fun NasRadio.restore() {
        switch(NasQuery.Mode.AP, 0x8148)
        settle(2150)
        if (mode(0x8239) == NasQuery.Mode.AP) return
        settle(2950)
        if (mode(0x8339) != NasQuery.Mode.AP) throw NasWifiFailure("AP not restored")
    }

    private suspend fun <T : Any> bounded(ms: Long, step: String, action: suspend () -> T): T =
        withTimeoutOrNull(ms) { action() } ?: throw NasWifiFailure(step)
}
