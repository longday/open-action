package dev.konraditurbe.osmosis.ui

import dev.konraditurbe.osmosis.ui.RemoteGestures.Action
import dev.konraditurbe.osmosis.ui.RemoteGestures.Delta
import org.junit.Assert.*
import org.junit.Test

class RemoteGesturesTest {
    private fun recognize(vararg moves: Delta, durationMs: Long = 250) =
        RemoteGestures.recognize(moves.toList(), 76f, durationMs)

    @Test fun parallelTwoFingerVerticalControlsVideo() {
        assertEquals(Action.START, recognize(Delta(3f, -100f), Delta(-8f, -85f)))
        assertEquals(Action.STOP, recognize(Delta(5f, 83f), Delta(-5f, 105f)))
    }

    @Test fun threeFingerHorizontalSwitchesOnce() {
        assertEquals(Action.QUICK_SWITCH, recognize(Delta(100f, 0f), Delta(88f, 8f), Delta(77f, 14f)))
        assertNull(recognize(Delta(-100f, 0f), Delta(88f, 8f), Delta(77f, 14f)))
        assertNull(recognize(Delta(100f, 0f), Delta(88f, 8f)))
    }

    @Test fun rejectsSingleTapPinchDiagonalAndLateMotion() {
        assertNull(recognize(Delta(0f, -100f)))
        assertNull(recognize(Delta(0f, -1f), Delta(0f, -2f)))
        assertNull(recognize(Delta(0f, -100f), Delta(0f, 100f)))
        assertNull(recognize(Delta(70f, -90f), Delta(80f, -95f)))
        assertNull(recognize(Delta(0f, -100f), Delta(0f, -100f), durationMs = 1_201))
        assertNull(recognize(Delta(0f, -100f), Delta(0f, -100f), durationMs = 10))
    }
}
