package io.longday.openaction.ui.main

import io.longday.openaction.net.DownloadFailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DownloadReasonTest {
    @Test fun everyFailureHasADistinctMessage() {
        val messages = DownloadFailureReason.entries.map(::reasonStringRes)
        assertFalse(0 in messages)
        assertEquals(DownloadFailureReason.entries.size, messages.distinct().size)
    }
}
