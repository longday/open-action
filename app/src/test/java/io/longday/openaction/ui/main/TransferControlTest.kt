package io.longday.openaction.ui.main

import io.longday.openaction.ui.main.TransferControl.Action.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import org.junit.Assert.*
import org.junit.Test

class TransferControlTest {
    @Test fun staleOrRepeatedActionsCannotToggleAnotherTransfer() {
        val control = TransferControl("new")
        assertFalse(control.accept("old", CANCEL))
        assertTrue(control.accept("new", PAUSE))
        assertFalse(control.accept("new", PAUSE))
        assertFalse(control.accept("old", RESUME))
        assertTrue(control.paused)
        assertTrue(control.accept("new", RESUME))
        assertFalse(control.checkpoint())
    }

    @Test fun cancelWhilePausedReleasesWriterButNeverStartsTheNextItem() {
        for (action in listOf(CANCEL, RESUME)) {
            val control = TransferControl("run")
            control.accept("run", PAUSE)
            val entering = CountDownLatch(1)
            val writer = FutureTask { entering.countDown(); control.checkpoint() }
            Thread(writer).apply { isDaemon = true }.start()
            try {
                assertTrue(entering.await(2, SECONDS))
                assertFalse(writer.isDone)
                assertTrue(control.accept("run", action))
                assertEquals(action == CANCEL, writer.get(2, SECONDS))
                if (action == CANCEL) assertFalse(control.accept("run", RESUME))
            } finally { writer.cancel(true) }
        }
    }
}
