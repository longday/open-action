package io.longday.openaction.export

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ClipMoveTest {
    private val original = ByteArray(300_000) { (it * 31 / 7).toByte() }
    private val clip = Clip("DCIM/DJI_001/a.MP4", original.size.toLong(), "a", 7)
    private val events = ArrayList<String>()

    private inner class Phone(start: ByteArray = ByteArray(0)) : Landing {
        val data = ByteArrayOutputStream().apply { write(start) }
        var full = false
        var damaged = false
        override val length get() = data.size().toLong()
        override fun append(buffer: ByteArray, count: Int) {
            if (full) throw StorageFailure()
            if (damaged) buffer[0]++
            data.write(buffer, 0, count)
        }
        override fun read(offset: Long, size: Int) = data.toByteArray().copyOfRange(offset.toInt(), offset.toInt() + size)
        override fun clear() = data.reset()
        override fun publish(digest: String) {
            assertEquals(Samples.digest(clip.bytes, ::read), digest)
            events += "publish"
        }
    }

    private inner class Camera : ExportSource {
        /** Bytes served before each connection breaks. */
        val breaks = ArrayDeque<Int>()
        val offsets = ArrayList<Long>()
        var unreadable = 0
        var deletes: () -> Boolean = { true }
        override fun list(previews: Boolean, progress: (Int, Int) -> Unit, checkpoint: () -> Unit) = error("unused")
        override fun read(clip: Clip, offset: Long, size: Int): ByteArray {
            if (unreadable-- > 0) throw IOException()
            return original.copyOfRange(offset.toInt(), offset.toInt() + size)
        }
        override fun copy(clip: Clip, offset: Long, sink: (ByteArray, Int) -> Unit) {
            offsets += offset
            val stop = breaks.removeFirstOrNull()
            var at = offset.toInt()
            val end = if (stop == null) original.size else minOf(original.size, at + stop)
            while (at < end) {
                val part = original.copyOfRange(at, minOf(end, at + 50_000))
                sink(part, part.size)
                at += part.size
            }
            if (stop != null) throw IOException("broken")
        }
        override fun delete(clip: Clip, preview: Boolean): Boolean {
            events += "delete"
            return deletes()
        }
        override fun close() = Unit
    }

    private val camera = Camera()
    private var cancelled = false
    private val shown = ArrayList<Long>()

    private fun move(phone: Phone, delete: Boolean = false) = runBlocking {
        ClipMove(camera, { if (cancelled) throw CancellationException() }, {}, { events += "room $it" }, { true })
            .run(clip, phone, delete) { shown += it }
    }

    @Test fun brokenTransferContinuesWhereItStopped() {
        camera.breaks += listOf(100_000, 0, 50_000)
        val phone = Phone()
        assertFalse(move(phone))
        assertEquals(listOf(0L, 100_000L, 100_000L, 150_000L), camera.offsets)
        assertArrayEquals(original, phone.data.toByteArray())
        assertEquals("publish", events.last())
    }

    @Test fun partialFileFromAnEarlierRunIsContinued() {
        val phone = Phone(original.copyOf(200_000))
        move(phone)
        assertEquals(listOf(200_000L), camera.offsets)
        assertArrayEquals(original, phone.data.toByteArray())
    }

    @Test fun progressStartsFromTheVerifiedPartOfAnEarlierRun() {
        move(Phone(original.copyOf()))
        assertEquals(listOf(clip.bytes), shown)
        assertEquals(emptyList<Long>(), camera.offsets)
        shown.clear()
        move(Phone(ByteArray(200_000)))
        assertEquals(0L, shown.first())
    }

    @Test fun cameraThatStopsAnsweringEndsTheRunAndKeepsThePartialFile() {
        camera.breaks += listOf(100_000, 0, 0, 0, 0, 0)
        val phone = Phone()
        assertThrows(SourceLost::class.java) { move(phone, delete = true) }
        assertEquals(100_000, phone.data.size())
        assertFalse("publish" in events || "delete" in events)
    }

    @Test fun differentContentIsNeverPublishedOrDeleted() {
        val phone = Phone().apply { damaged = true }
        assertThrows(IOException::class.java) { move(phone, delete = true) }
        assertEquals(0, phone.data.size())
        assertFalse("publish" in events || "delete" in events)
    }

    /** The card and internal memory can hold different clips with one path and size. */
    @Test fun partialFileOfAnotherClipIsNotContinued() {
        // Same first 64 KB, and it ends before the middle sample of the whole file.
        val phone = Phone(ByteArray(100_000) { if (it < 64 * 1024) original[it] else 0 })
        assertTrue(move(phone, delete = true))
        assertEquals(listOf(0L), camera.offsets)
        assertArrayEquals(original, phone.data.toByteArray())
    }

    @Test fun cameraCopyIsDeletedOnlyOnRequestAndAfterPublishing() {
        move(Phone())
        assertFalse("delete" in events)
        events.clear()
        assertTrue(move(Phone(), delete = true))
        assertEquals(listOf("publish", "delete"), events.takeLast(2))
        camera.deletes = { throw IOException("no answer") }
        assertFalse(move(Phone(), delete = true))
    }

    @Test fun busyCameraIsAskedAgainDuringVerification() {
        camera.unreadable = 2
        move(Phone())
        assertEquals("publish", events.last())
        camera.unreadable = 100
        assertThrows(IOException::class.java) { move(Phone()) }
    }

    @Test fun fullPhoneIsNotRetried() {
        assertThrows(StorageFailure::class.java) { move(Phone().apply { full = true }) }
        assertEquals(1, camera.offsets.size)
    }

    @Test fun reachedLimitWaitsAndContinues() {
        val big = Clip("DCIM/big.MP4", 200L * 1024 * 1024, "big")
        var length = 0L
        val phone = object : Landing {
            override val length get() = length
            override fun append(buffer: ByteArray, count: Int) { length += count }
            override fun read(offset: Long, size: Int) = ByteArray(size)
            override fun clear() { length = 0 }
            override fun publish(digest: String) { events += "publish" }
        }
        val offsets = ArrayList<Long>()
        val source = object : ExportSource {
            override fun list(previews: Boolean, progress: (Int, Int) -> Unit, checkpoint: () -> Unit) = error("unused")
            override fun read(clip: Clip, offset: Long, size: Int) = ByteArray(size)
            override fun copy(clip: Clip, offset: Long, sink: (ByteArray, Int) -> Unit) {
                offsets += offset
                val buffer = ByteArray(1024 * 1024)
                repeat(((clip.bytes - offset) / buffer.size).toInt()) { sink(buffer, buffer.size) }
            }
            override fun delete(clip: Clip, preview: Boolean) = false
            override fun close() = Unit
        }
        var room = false
        var waited = 0
        runBlocking {
            ClipMove(source, {}, {}, { waited++; if (offsets.isNotEmpty()) room = true }, { room }).run(big, phone, false) {}
        }
        assertEquals(listOf(0L, 64L * 1024 * 1024), offsets)
        assertEquals(2, waited)
        assertEquals(big.bytes, length)
        assertEquals(listOf("publish"), events)
    }

    @Test fun stoppingKeepsThePartialFile() {
        cancelled = true
        val phone = Phone(original.copyOf(1000))
        assertThrows(CancellationException::class.java) { move(phone) }
        assertEquals(1000, phone.data.size())
    }
}
