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
    enum class Result { STOPPED, START_FAILED, STOP_UNCONFIRMED }
    private enum class Phase { SETUP, STARTING, ACTIVE, STOPPING, CLOSED }
    private var phase = Phase.SETUP
    private var attempts = 0
    private var sent = false
    private var startFailed = false
    val mayBeSending get() = phase == Phase.ACTIVE || phase == Phase.STOPPING ||
        (phase == Phase.STARTING && sent)
    private var deadline: Runnable? = null

    fun start() {
        if (phase != Phase.SETUP) return
        phase = Phase.STARTING
        transmit()
    }

    fun stop() {
        when (phase) {
            Phase.SETUP -> finish(Result.STOPPED)
            Phase.STARTING -> if (sent) beginStop() else finish(Result.STOPPED)
            Phase.ACTIVE -> beginStop()
            Phase.STOPPING, Phase.CLOSED -> Unit
        }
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
        }.also { schedule(it, if (stopping) 2_000L else 8_000L) }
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
                payload.size == 1 && payload[0].toInt() == 0) finish(Result.STOPPED)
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
        finished(if (startFailed && result == Result.STOPPED) Result.START_FAILED else result)
    }
}
