package dev.konraditurbe.osmosis.rsdk

import org.junit.Assert.*
import org.junit.Test

class CameraWakeTest {
    @Test fun androidManufacturerEncodingMatchesTheDocumentedWkpField() {
        val id = CameraWake.MANUFACTURER_ID
        val field = byteArrayOf(0x0a, 0xff.toByte(), id.toByte(), (id ushr 8).toByte(),
            *CameraWake.manufacturerPayload("a1:b2:c3:d4:e5:f6")!!)
        assertEquals("0aff574b50f6e5d4c3b2a1", field.joinToString("") { "%02x".format(it.toInt() and 0xff) })
        assertEquals(2000, CameraWake.BROADCAST_MS)
    }

    @Test fun rejectsInvalidAndBroadcastAddresses() {
        for (value in listOf("", "ABCDEF", "A1:B2:C3:D4:E5", "XX:B2:C3:D4:E5:F6",
            "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", " A1:B2:C3:D4:E5:F6")) {
            assertNull(value, CameraWake.manufacturerPayload(value))
        }
    }

    @Test fun processRestartRetainsOnlyUnexpiredRequestsFromSameBoot() {
        val address = "A1:B2:C3:D4:E5:F6"
        var persisted = emptyMap<String, Long>()
        val before = CameraWake.RecentSleep { persisted = it.toMap() }
        before.mark(address, 0xFF55, 5000L)
        val snapshot = mutableMapOf<String, Any>("boot" to 3).apply { putAll(persisted) }
        val after = CameraWake.RecentSleep { persisted = it.toMap() }
        after.restore(snapshot, 3, 6000L)
        assertFalse(after.ready(address, 12999L))
        assertTrue(after.ready(address, 13000L))
        after.clear(address)
        assertTrue(persisted.isEmpty())
        for ((boot, now) in listOf(4 to 13000L, -1 to 13000L, 3 to 4000L, 3 to 1745001L)) {
            after.restore(snapshot, boot, now)
            assertFalse(after.ready(address, 13000L))
        }
    }

    @Test fun refreshesAtBothWakeBoundariesAndNotAfterExpiry() {
        val ledger = CameraWake.RecentSleep()
        val id = "A1:B2:C3:D4:E5:F6"
        ledger.mark(id, 0xFF55, 1000)
        assertEquals(9000L, ledger.nextChange(id, 8999))
        assertEquals(1741001L, ledger.nextChange(id, 9000))
        assertEquals(1741001L, ledger.nextChange(id, 1741000))
        assertNull(ledger.nextChange(id, 1741001))
        assertNull(ledger.nextChange("A1:B2:C3:D4:E5:F7", 9000))
    }
    @Test fun permitsOnlyRecentCommandOnSameKnownSupportedCamera() {
        val ledger = CameraWake.RecentSleep()
        val a = "A1:B2:C3:D4:E5:F6"
        val b = "A1:B2:C3:D4:E5:F7"
        assertFalse(ledger.ready(a, 20_000))
        ledger.mark(a, null, 10_000)
        ledger.mark(b, 0xFF66, 10_000)
        assertFalse(ledger.ready(a, 20_000))
        assertFalse(ledger.ready(b, 20_000))
        ledger.mark(a, 0xFF55, 10_000)
        assertFalse(ledger.ready(a, 9_999))
        assertFalse(ledger.ready(a, 17_999))
        assertTrue(ledger.ready(a.lowercase(), 18_000))
        assertFalse(ledger.ready(b, 18_000))
        assertTrue(ledger.ready(a, 10_000 + 29 * 60_000))
        assertFalse(ledger.ready(a, 10_001 + 29 * 60_000))
        ledger.clear(a.lowercase())
        assertFalse(ledger.ready(a, 25_000))
    }
}
