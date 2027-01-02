package io.longday.openaction.core

import io.sentry.Breadcrumb
import io.sentry.SentryEvent
import io.sentry.protocol.Device
import io.sentry.protocol.SentryException
import io.sentry.protocol.SentryStackFrame
import io.sentry.protocol.SentryStackTrace
import io.sentry.protocol.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ErrorReportsTest {
    @Test fun reportKeepsOnlyAllowedDetails() {
        val event = ErrorReports.onlyAllowed(SentryEvent().apply {
            user = User().apply { id = "installation" }
            exceptions = listOf(SentryException().apply { type = "IOException"; value = "DJI_0001.MP4 at 192.168.2.1" })
            breadcrumbs = listOf(Breadcrumb().apply { category = "ui.click" }, Breadcrumb().apply { category = "open_action" })
            setTag("reason", "TIMEOUT")
            setTag("installerStore", "x")
            contexts.setDevice(Device().apply { model = "Phone"; name = "Owner's phone"; id = "installation"; locale = "ru_RU" })
            contexts.set("memory_info", mapOf("free" to 1))
        })
        assertNull(event.user!!.id)
        assertEquals("IOException", event.exceptions!!.single().type)
        assertNull(event.exceptions!!.single().value)
        assertEquals(listOf("open_action"), event.breadcrumbs!!.map { it.category })
        assertEquals(mapOf("reason" to "TIMEOUT"), event.tags)
        assertNull(event.contexts.get("memory_info"))
        val device = event.contexts.device!!
        assertEquals("Phone", device.model)
        assertEquals(listOf(null, null, null), listOf(device.name, device.id, device.locale))
    }

    @Test fun sameProblemGoesOnceADayAndAllTogetherAreLimited() {
        val hour = 3_600_000L
        val first = ReportLimit.admit(emptyMap(), "silent", 0L)!!
        assertNull(ReportLimit.admit(first, "silent", 23 * hour))
        assertEquals(setOf("silent"), ReportLimit.admit(first, "silent", 24 * hour)!!.keys)
        var sent = emptyMap<String, Long>()
        repeat(ReportLimit.DAILY) { sent = ReportLimit.admit(sent, "problem $it", it * hour)!! }
        assertNull(ReportLimit.admit(sent, "one more", 23 * hour))
        assertEquals("one more", ReportLimit.admit(sent, "one more", 24 * hour)!!.keys.last())
    }

    @Test fun crashesInDifferentPlacesAreDifferentProblems() {
        fun crash(line: Int) = SentryEvent().apply {
            fingerprints = emptyList()
            exceptions = listOf(SentryException().apply {
                type = "IOException"
                stacktrace = SentryStackTrace(listOf(SentryStackFrame().apply { isInApp = true; module = "Main"; function = "run"; lineno = line }))
            })
        }
        assertEquals("IOException Main.run:1", ErrorReports.kind(crash(1)))
        assertNotEquals(ErrorReports.kind(crash(1)), ErrorReports.kind(crash(2)))
    }

    @Test fun logLinesAreLimitedForADay() {
        var lines = ReportLimit.Lines(0L, 0)
        val start = 1_800_000_000_000L
        repeat(ReportLimit.DAILY_LINES) { lines = ReportLimit.line(lines, start + it)!! }
        assertNull(ReportLimit.line(lines, start + 86_399_999L))
        assertEquals(1, ReportLimit.line(lines, start + 86_400_000L)!!.count)
    }

    @Test fun linkEndsHaveFixedReasons() {
        assertEquals(LinkEnd.GATT_STATUS, LinkEnd.of("CONNECT disconnected status=133"))
        assertEquals(133, LinkEnd.status("CONNECT disconnected status=133"))
        assertEquals(LinkEnd.TIMEOUT, LinkEnd.of("MTU timeout"))
        assertEquals(LinkEnd.NO_ANSWER, LinkEnd.of("camera does not answer"))
        assertEquals(LinkEnd.NOT_APPROVED, LinkEnd.of("Camera didn't approve the R-SDK connection (approve it on-screen, then retry)"))
        assertEquals(LinkEnd.OTHER, LinkEnd.of("aa:bb:cc is gone"))
    }
}
