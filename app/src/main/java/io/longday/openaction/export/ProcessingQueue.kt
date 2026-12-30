package io.longday.openaction.export

import kotlinx.coroutines.channels.Channel

/** Processes originals one at a time while the transfer adds more. A failed one stays in [waiting] and is not repeated. */
internal class ProcessingQueue<T>(
    private val waiting: () -> List<T>,
    /**
     * Gets the original, its number, how many are known so far and whether a later one can still come.
     * False means the original waits for it.
     */
    private val process: suspend (T, Int, Int, Boolean) -> Boolean,
) {
    private val arrivals = Channel<Unit>(Channel.CONFLATED)
    private val settled = HashSet<T>()

    fun arrived() {
        arrivals.trySend(Unit)
    }

    /** Nothing more arrives. [run] ends after the originals that still wait. */
    fun close() {
        arrivals.close()
    }

    suspend fun run() {
        for (arrival in arrivals) drain(last = false)
        drain(last = true)
    }

    private suspend fun drain(last: Boolean) {
        val postponed = HashSet<T>()
        while (true) {
            val left = waiting().filter { it !in settled }
            val ready = left.firstOrNull { it !in postponed }
            // Everything else is processed and nothing more arrives, so waiting ends.
            val next = ready ?: left.firstOrNull()?.takeIf { last } ?: return
            val done = process(next, settled.size + 1, settled.size + left.size, ready != null)
            if (done || ready == null) {
                settled += next
                postponed.clear()
            } else postponed += next
        }
    }
}
