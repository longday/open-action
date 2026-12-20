package dev.konraditurbe.osmosis.core

import org.junit.Assert.*
import org.junit.Test

class FailureLogTest {
    @Test fun missingMessageLeavesOnlyOperationAndClass() {
        for (message in listOf(null, "", " \t\n")) {
            assertEquals("Write failed: SecurityException", describeFailure("Write", SecurityException(message)))
        }
    }

    @Test fun messageIsOneTrimmedLine() {
        assertEquals("Write failed: Exception: first second third end",
            describeFailure("Write", Exception("  first\r\nsecond\tthird\u2028end  ")))
    }

    @Test fun messageLimitIncludesEllipsisOnlyWhenTruncated() {
        val limit = "x".repeat(160)
        assertEquals("Read failed: Exception: $limit", describeFailure("Read", Exception(limit)))
        assertEquals("Read failed: Exception: " + "x".repeat(159) + "…",
            describeFailure("Read", Exception(limit + "x")))
    }

    @Test fun suppressesRepeatsUntilIntervalExpiresOrWriteSucceeds() {
        val log = BoundedFailureLog(15_000)
        assertTrue(log.shouldLog(0))
        assertFalse(log.shouldLog(14_999))
        assertTrue(log.shouldLog(15_000))
        assertFalse(log.shouldLog(15_001))
        log.succeeded()
        assertTrue(log.shouldLog(15_002))
    }
}
