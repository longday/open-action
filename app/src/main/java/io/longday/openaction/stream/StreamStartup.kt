package io.longday.openaction.stream

enum class StreamStep { BLUETOOTH, PAIRING, PREPARATION, WIFI, STABILIZATION, CONFIGURATION, START_ACK }

/** One attempt, owned by the coordinator on the main thread. Times use elapsedRealtime. */
internal class StreamStartup(val profileName: String, stabilization: Boolean, private val started: Long) {
    enum class State { PENDING, CURRENT, COMPLETE, FAILED, CANCELLED }

    val steps = StreamStep.entries.filter { stabilization || it != StreamStep.STABILIZATION }
    private val durations = LongArray(StreamStep.entries.size)
    private var index = 0
    private var entered = started
    private var state = State.CURRENT
    val current get() = steps[index]
    val running get() = state == State.CURRENT
    var awaitingApproval = false
        private set

    fun advance(step: StreamStep, now: Long, approval: Boolean = false): Boolean {
        if (!running) return false
        if (approval) {
            if (current != StreamStep.PAIRING || step != current || awaitingApproval) return false
            awaitingApproval = true
            return true
        }
        if (steps.getOrNull(index + 1) != step) return false
        durations[current.ordinal] = now - entered
        entered = now
        index++
        awaitingApproval = false
        return true
    }

    fun acknowledgeStart(now: Long) {
        if (current == StreamStep.START_ACK) finish(State.COMPLETE, now)
    }

    fun fail(now: Long) = finish(State.FAILED, now)
    fun cancel(now: Long) = finish(State.CANCELLED, now)

    private fun finish(result: State, now: Long) {
        if (!running) return
        durations[current.ordinal] = now - entered
        state = result
        awaitingApproval = false
    }

    fun stateOf(step: StreamStep) = when {
        step < current -> State.COMPLETE
        step > current -> State.PENDING
        else -> state
    }

    fun elapsed(step: StreamStep, now: Long): Long? = when (stateOf(step)) {
        State.PENDING -> null
        State.CURRENT -> now - entered
        else -> durations[step.ordinal]
    }

    fun total(now: Long) = if (running) now - started else entered - started + durations[current.ordinal]
}
