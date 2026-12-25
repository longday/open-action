package io.longday.openaction.stream

import io.longday.openaction.duml.OsmoCommands

/** Start and Stop share a reply type but have different echoed message ids.
 * All callbacks, including the deadline and BLE notifications, run on the main looper. */
internal class StreamCommands(
    private val schedule: (Runnable, Long) -> Unit,
    private val cancelTimer: (Runnable) -> Unit,
    private val send: (stop: Boolean) -> Boolean,
    private val started: () -> Unit,
    private val finished: (Result) -> Unit,
) {
    enum class Result {
        CANCELLED, START_FAILED, STOP_ACKNOWLEDGED, STOP_UNCONFIRMED;

        val canResume get() = this == CANCELLED || this == STOP_ACKNOWLEDGED
    }
    private enum class Phase { SETUP, STARTING, ACTIVE, STOPPING, OBSERVING, RETRY_PENDING, CLOSED }
    private var retriedAfterWarning = false
    private var standalone = false
    private var phase = Phase.SETUP
    private var attempts = 0
    private var sent = false
    private var startFailed = false
    val observing get() = phase == Phase.OBSERVING
    val mayBeSending get() = phase == Phase.ACTIVE || phase == Phase.STOPPING || observing || phase == Phase.RETRY_PENDING ||
        (phase == Phase.STARTING && sent)
    private var deadline: Runnable? = null

    fun stopExisting() {
        if (phase != Phase.SETUP) return
        standalone = true
        beginStop()
    }

    fun start() {
        if (phase != Phase.SETUP) return
        phase = Phase.STARTING
        transmit()
    }

    fun stop() {
        when (phase) {
            Phase.SETUP -> finish(Result.CANCELLED)
            Phase.STARTING -> if (sent) beginStop() else finish(Result.CANCELLED)
            Phase.ACTIVE -> beginStop()
            Phase.STOPPING -> if (standalone && !sent && !retriedAfterWarning) finish(Result.CANCELLED)
            Phase.OBSERVING, Phase.RETRY_PENDING, Phase.CLOSED -> Unit
        }
    }

    fun receiverWarning() {
        if (!observing) return
        if (retriedAfterWarning) {
            finish(Result.STOP_UNCONFIRMED)
            return
        }
        retriedAfterWarning = true
        // The five warning requests occupy GATT for ~400 ms with mandatory replies.
        deadline?.let(cancelTimer)
        phase = Phase.RETRY_PENDING
        deadline = Runnable { beginStop() }.also { schedule(it, 750L) }
    }

    private fun beginStop() {
        deadline?.let(cancelTimer)
        phase = Phase.STOPPING
        attempts = 0
        sent = false
        transmit()
    }

    private fun transmit() {
        val stopping = phase == Phase.STOPPING
        attempts++
        if (send(stopping)) sent = true
        deadline = Runnable {
            when {
                stopping && attempts >= 3 -> finish(Result.STOP_UNCONFIRMED)
                stopping -> transmit()
                attempts >= 2 -> {
                    startFailed = true
                    if (sent) beginStop() else finish(Result.START_FAILED)
                }
                else -> transmit()
            }
        }.also { schedule(it, if (stopping && attempts < 3) 2_000L else 8_000L) }
    }

    fun reply(id: Int, payload: ByteArray) {
        if (!sent) return
        when (phase) {
            Phase.STARTING -> {
                if (id != OsmoCommands.startStreamId) return
                deadline?.let(cancelTimer)
                if (payload.isEmpty() || payload[0].toInt() != 0) {
                    startFailed = true
                    beginStop()
                } else {
                    phase = Phase.ACTIVE
                    started()
                }
            }
            Phase.STOPPING -> if (id == OsmoCommands.stopStreamId &&
                payload.size == 1 && payload[0].toInt() == 0) {
                // Action 6 can reconnect 14 s after acknowledging Stop. Keep BLE for late warnings.
                deadline?.let(cancelTimer)
                phase = Phase.OBSERVING
                deadline = Runnable { finish(Result.STOP_ACKNOWLEDGED) }.also { schedule(it, 20_000L) }
            }
            else -> Unit
        }
    }

    fun close() {
        phase = Phase.CLOSED
        deadline?.let(cancelTimer)
        deadline = null
    }

    private fun finish(result: Result) {
        close()
        finished(if (startFailed && result == Result.STOP_ACKNOWLEDGED) Result.START_FAILED else result)
    }
}
