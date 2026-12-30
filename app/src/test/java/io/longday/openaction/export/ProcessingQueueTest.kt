package io.longday.openaction.export

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ProcessingQueueTest {
    private val waiting = mutableListOf<String>()
    private val log = mutableListOf<String>()

    @Test fun processesAnOriginalBeforeTheTransferEndsAndOneAtATime() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val queue = ProcessingQueue({ waiting.toList() }) { item, index, count, _ ->
            log += "$item $index/$count"
            if (item == "a") gate.await()
            waiting.remove(item)
        }
        val run = launch(start = CoroutineStart.UNDISPATCHED) { queue.run() }
        yield()
        assertTrue(log.isEmpty())
        waiting += "a"
        queue.arrived()
        yield()
        assertEquals(listOf("a 1/1"), log)
        // Processing falls behind: the transfer goes on and nothing starts beside the first file.
        for (item in listOf("b", "c")) {
            waiting += item
            queue.arrived()
        }
        yield()
        assertEquals(1, log.size)
        gate.complete(Unit)
        queue.close()
        run.join()
        assertEquals(listOf("a 1/1", "b 2/3", "c 3/3"), log)
    }

    @Test fun failedOriginalStaysWaitingAndIsNotRepeated() = runBlocking {
        waiting += listOf("bad", "good")
        val queue = ProcessingQueue({ waiting.toList() }) { item, _, _, _ ->
            log += item
            if (item != "bad") waiting -= item
            true
        }
        queue.arrived()
        queue.close()
        queue.run()
        assertEquals(listOf("bad", "good"), log)
        assertEquals(listOf("bad"), waiting)
    }

    @Test fun postponedOriginalIsTriedAgainAfterALaterOne() = runBlocking {
        waiting += listOf("early", "next")
        val queue = ProcessingQueue({ waiting.toList() }) { item, index, count, _ ->
            log += "$item $index/$count"
            if (item == "early" && "next" in waiting) false else waiting.remove(item)
        }
        queue.arrived()
        queue.close()
        queue.run()
        assertEquals(listOf("early 1/2", "next 1/2", "early 2/2"), log)
    }

    @Test fun waitingEndsOnlyAfterEverythingElseIsProcessed() = runBlocking {
        waiting += listOf("a", "b", "c")
        val queue = ProcessingQueue({ waiting.toList() }) { item, _, _, canWait ->
            log += "$item $canWait"
            if (item == "c") waiting.remove(item) else if (canWait) false else item == "a" && waiting.remove(item)
        }
        queue.close()
        queue.run()
        // The last one refuses even now and stays for the next run.
        assertEquals(listOf("a true", "b true", "c true", "a true", "b true", "a false", "b true", "b false"), log)
        assertEquals(listOf("b"), waiting)
    }

    @Test fun originalsLeftByAnEarlierRunNeedNoTransfer() = runBlocking {
        waiting += "old"
        val queue = ProcessingQueue({ waiting.toList() }) { item, _, _, _ -> log.add(item) }
        queue.close()
        queue.run()
        assertEquals(listOf("old"), log)
    }
}
