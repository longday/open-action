package io.longday.openaction.ui.main

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Only the writer waits. Replaying an old notification must never toggle a later run. */
internal class TransferControl(val id: String) {
    enum class Action { PAUSE, RESUME, CANCEL }
    private val lock = ReentrantLock()
    private val ready = lock.newCondition()
    @Volatile var paused = false
        private set
    @Volatile var cancelled = false
        private set

    fun accept(owner: String, action: Action): Boolean = lock.withLock {
        if (owner != id || cancelled) return false
        if (action == Action.CANCEL) cancelled = true
        val next = action == Action.PAUSE
        if (!cancelled && next == paused) return false
        paused = next
        if (!paused) ready.signalAll()
        true
    }

    fun checkpoint(): Boolean {
        if (paused) lock.withLock { while (paused) ready.await() }
        return cancelled
    }
}
