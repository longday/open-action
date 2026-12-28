package io.longday.openaction.nas

import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.nas.NasTransferService.Failure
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
internal class NasWifiFailure(
    val step: String, val code: Int? = null, val failure: Failure = Failure.CAMERA,
) : IOException(step)

/** Finding the password or checking the setup is the owner's time, not a camera deadline. */
internal const val OWNER_STEP_MS = 300_000L

/** A fresh paired connection owns one scan and stays alive until the receiver closes. */
internal class NasCameraLan(
    private val connect: suspend (() -> Unit) -> NasRadio,
    private val settle: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun <T> use(
        choose: suspend (List<NasWifiScan.Network>) -> NasSelection?,
        deliver: suspend (NasSubmission) -> T,
    ): T = coroutineScope {
        val owner = currentCoroutineContext().job
        val radio = connect { owner.cancel(NasLinkLost()) }
        try {
            if (radio.mode(0x8039) != NasQuery.Mode.AP) throw NasWifiFailure("initial mode")
            // The command can take effect even if the reply is lost.
            try {
                radio.switch(NasQuery.Mode.STATION, 0x8048)
                settle(1900)
                if (radio.mode(0x8139) != NasQuery.Mode.STATION) throw NasWifiFailure("station mode")
                settle(460)
                val scan = NasWifiScan(0x80ab)
                val snapshot = when (val result = bounded(18_500, "scan timeout", Failure.SCAN) {
                    radio.exchange(scan.request(), scan::accept)
                }) {
                    is NasWifiScan.Snapshot -> result
                    is NasWifiScan.Rejected -> throw NasWifiFailure("scan rejected", result.code, Failure.SCAN)
                    NasWifiScan.Timeout -> throw NasWifiFailure("scan timeout", failure = Failure.SCAN)
                }
                val usable = snapshot.networks.filter { it.supported && it.ssid.isNotEmpty() }
                if (usable.isEmpty()) throw NasWifiFailure("no usable networks", failure = Failure.SCAN)
                val selected = bounded(OWNER_STEP_MS, "selection timeout", Failure.EXPIRED) {
                    choose(usable) ?: throw CancellationException("Network selection cancelled")
                }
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
                when (val result = bounded(21_500, "join timeout", Failure.JOIN) { radio.exchange(frame, join::reply) }) {
                    NasWifiJoin.Accepted -> Unit
                    is NasWifiJoin.Rejected -> throw NasWifiFailure("join rejected", result.code, Failure.JOIN)
                    is NasWifiJoin.Unexpected -> throw NasWifiFailure("unexpected join reply", result.status, Failure.JOIN)
                    NasWifiJoin.Timeout -> throw NasWifiFailure("join timeout", failure = Failure.JOIN)
                }
                if (radio.mode(0x8439) != NasQuery.Mode.STATION) throw NasWifiFailure("station lost", failure = Failure.JOIN)
                currentCoroutineContext().ensureActive()
                NasSubmission(radio).use({ connect {} }, deliver)
            } finally {
                withContext(NonCancellable) {
                    bounded(24_000, "AP recovery timeout") { restore(radio) }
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
        ms: Long, step: String, failure: Failure = Failure.CAMERA, action: suspend () -> T,
    ): T = withTimeoutOrNull(ms) { action() } ?: throw NasWifiFailure(step, failure = failure)
}
