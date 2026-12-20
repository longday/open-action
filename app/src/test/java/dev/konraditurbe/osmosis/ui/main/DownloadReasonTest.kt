package dev.konraditurbe.osmosis.ui.main

import dev.konraditurbe.osmosis.net.DownloadFailureReason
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
