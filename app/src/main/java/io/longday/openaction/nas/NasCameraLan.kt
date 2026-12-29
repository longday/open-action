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

internal enum class NasFailure { NETWORK, RECEIVER, STORAGE, CAMERA, SCAN, JOIN, CLEANUP }

internal class NasLinkLost : CancellationException()
internal class NasSelection(val entry: NasWifiScan.Network, val password: ByteArray)
internal class NasWifiFailure(
    val step: String, val code: Int? = null, val failure: NasFailure = NasFailure.CAMERA,
) : IOException(step)

/** A fresh paired connection owns one scan and stays alive until the receiver closes. */
internal class NasCameraLan(
    private val connect: suspend (() -> Unit) -> NasRadio,
    private val settle: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun <T> use(
        choose: (List<NasWifiScan.Network>) -> NasSelection,
        deliver: suspend (NasSubmission) -> T,
    ): T = coroutineScope {
        val owner = currentCoroutineContext().job
        val radio = connect { owner.cancel(NasLinkLost()) }
        try {
            if (radio.mode(0x7039) != NasQuery.Mode.AP) {
                // An interrupted session could not restore the camera.
                radio.switch(NasQuery.Mode.AP, 0x7048)
                settle(2150)
                if (radio.mode(0x7139) != NasQuery.Mode.AP) throw NasWifiFailure("initial mode")
            }
            // The command can take effect even if the reply is lost.
            try {
                radio.switch(NasQuery.Mode.STATION, 0x8048)
                settle(1900)
                if (radio.mode(0x8139) != NasQuery.Mode.STATION) throw NasWifiFailure("station mode")
                settle(460)
                val scan = NasWifiScan(0x80ab)
                val snapshot = when (val result = bounded(18_500, "scan timeout", NasFailure.SCAN) {
                    radio.exchange(scan.request(), scan::accept)
                }) {
                    is NasWifiScan.Snapshot -> result
                    is NasWifiScan.Rejected -> throw NasWifiFailure("scan rejected", result.code, NasFailure.SCAN)
                    NasWifiScan.Timeout -> throw NasWifiFailure("scan timeout", failure = NasFailure.SCAN)
                }
                val usable = snapshot.networks.filter { it.supported && it.ssid.isNotEmpty() }
                if (usable.isEmpty()) throw NasWifiFailure("no usable networks", failure = NasFailure.SCAN)
                val selected = choose(usable)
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
                when (val result = bounded(21_500, "join timeout", NasFailure.JOIN) { radio.exchange(frame, join::reply) }) {
                    NasWifiJoin.Accepted -> Unit
                    is NasWifiJoin.Rejected -> throw NasWifiFailure("join rejected", result.code, NasFailure.JOIN)
                    is NasWifiJoin.Unexpected -> throw NasWifiFailure("unexpected join reply", result.status, NasFailure.JOIN)
                    NasWifiJoin.Timeout -> throw NasWifiFailure("join timeout", failure = NasFailure.JOIN)
                }
                if (radio.mode(0x8439) != NasQuery.Mode.STATION) throw NasWifiFailure("station lost", failure = NasFailure.JOIN)
                currentCoroutineContext().ensureActive()
                NasSubmission(radio).use({ connect {} }, deliver)
            } finally {
                withContext(NonCancellable) {
                    bounded(24_000, "AP recovery timeout", NasFailure.CLEANUP) { restore(radio) }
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

    private suspend fun restore(original: NasRadio) {
        var link = original
        var id = 0x8148
        try {
            while (true) {
                try {
                    if (link.disconnected) {
                        link.close()
                        link = connect {}
                    }
                    try {
                        link.switch(NasQuery.Mode.AP, id++)
                    } catch (failure: NasWifiFailure) {
                        // The camera may already have switched despite a missing ACK.
                        if (link.disconnected) throw failure
                    }
                    settle(2150)
                    if (link.mode(id++) == NasQuery.Mode.AP) return
                } catch (_: NasWifiFailure) {
                    // Only AP restoration is idempotent. Never replay selection or a job.
                }
                delay(500)
            }
        } finally {
            if (link !== original) link.close()
        }
    }

    private suspend fun <T : Any> bounded(
        ms: Long, step: String, failure: NasFailure = NasFailure.CAMERA, action: suspend () -> T,
    ): T = withTimeoutOrNull(ms) { action() } ?: throw NasWifiFailure(step, failure = failure)
}
