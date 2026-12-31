package io.longday.openaction.stream

import io.longday.openaction.duml.DjiMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamReadingsTest {
    private fun push(type: Int, payload: ByteArray) = DjiMessage(0x0201, 1, type, payload)

    private fun state(flags: Int, total: Int, free: Int, seconds: Int) = ByteArray(60).also {
        it[0] = flags.toByte()
        for (i in 0..3) {
            it[5 + i] = (total shr (8 * i)).toByte()
            it[9 + i] = (free shr (8 * i)).toByte()
        }
        it[29] = seconds.toByte()
        it[30] = (seconds shr 8).toByte()
    }

    @Test fun showsSpaceAndTimeOnlyWhileTheCameraRecords() {
        val recording = StreamReadings().observe(push(0x800200, state(0x81, 121_785, 109_748, 754)))
        assertEquals(StreamReadings(freeMb = 109_748, recordedS = 754, statusSeen = true), recording)
        for (idle in listOf(0x01, 0x41, 0xC1)) {
            assertEquals(null, recording.observe(push(0x800200, state(idle, 121_785, 109_000, 754))).recordedS)
        }
    }

    @Test fun anUnmountedStoreKeepsTheLastSpace() {
        val known = StreamReadings(freeMb = 500)
        assertEquals(500L, known.observe(push(0x800200, state(0x01, 0, 0, 0))).freeMb)
    }

    private fun storage(card: Int, cardFree: Int, builtIn: Int, builtInFree: Int) = ByteArray(40).also {
        for ((at, value) in listOf(6 to card, 10 to cardFree, 24 to builtIn, 28 to builtInFree)) {
            for (i in 0..3) it[at + i] = (value shr (8 * i)).toByte()
        }
    }

    @Test fun readsSpaceFromTheStorageMessageWhenNoStatusArrives() {
        val card = StreamReadings().observe(push(0xDC0200, storage(976_220, 838_112, 51_397, 50_000)))
        assertEquals(838_112L, card.freeMb)
        assertEquals(50_000L, StreamReadings().observe(push(0xDC0200, storage(0, 0, 51_397, 50_000))).freeMb)
        val gone = push(0xDC0200, storage(0, 0, 0, 0))
        assertEquals(838_112L, card.observe(gone).freeMb)
        assertEquals(null, StreamReadings().observe(push(0xDC0200, storage(0, 0, 0, 0).copyOf(22))).freeMb)
        val status = card.observe(push(0x800200, state(0x01, 51_397, 50_000, 0)))
        assertEquals(50_000L, status.observe(push(0xDC0200, storage(976_220, 838_112, 51_397, 50_000))).freeMb)
    }

    @Test fun readsBothBatteryLayoutsAndIgnoresReplies() {
        val long = ByteArray(34).also { it[20] = 84 }
        val short = ByteArray(13).also { it[12] = 83 }
        val first = StreamReadings().observe(push(0x020D00, long))
        assertEquals(84, first.battery)
        assertEquals(83, first.observe(push(0x020D00, short)).battery)
        assertEquals(first, first.observe(push(0x800280, state(0x81, 100, 50, 5))))
        assertEquals(first, first.observe(push(0x020D00, ByteArray(34).also { it[20] = -1 })))
    }
}
