package io.longday.openaction.nas

import java.util.PriorityQueue
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

/** Drive both coroutine delays and timeout callbacks without waiting for real camera deadlines. */
@OptIn(InternalCoroutinesApi::class)
internal class NasClock : CoroutineDispatcher(), Delay {
    private class Event(val at: Long, val order: Int, val action: Runnable)
    private val queue = PriorityQueue(compareBy(Event::at, Event::order))
    private var now = 0L
    private var serial = 0

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queue.add(Event(now, serial++, block))
    }

    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle {
        val event = Event(now + timeMillis, serial++, block)
        queue.add(event)
        return DisposableHandle { queue.remove(event) }
    }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        val event = invokeOnTimeout(timeMillis, { continuation.resume(Unit) }, continuation.context)
        continuation.invokeOnCancellation { event.dispose() }
    }

    fun <T> run(block: suspend CoroutineScope.() -> T): T {
        val result = CoroutineScope(this).async(block = block)
        while (!result.isCompleted) {
            val event = queue.remove()
            now = event.at
            event.action.run()
        }
        return runBlocking { result.await() }
    }
}
