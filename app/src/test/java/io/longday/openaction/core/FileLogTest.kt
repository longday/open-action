package io.longday.openaction.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileLogTest {
    @Test fun recentLinesNeedNoFileAndStayBounded() {
        val (_, start) = FileLog.since(Long.MAX_VALUE)
        FileLog.write("first")
        val (one, afterOne) = FileLog.since(start)
        assertEquals(1, one.size)
        assertTrue(one.single().endsWith("] first"))

        repeat(6000) { FileLog.write("line $it") }
        val (kept, total) = FileLog.since(afterOne)
        assertEquals(afterOne + 6000, total)
        assertEquals(5000, kept.size)
        assertTrue(kept.last().endsWith("line 5999"))
        assertEquals(emptyList<String>(), FileLog.since(total).first)
    }
}
