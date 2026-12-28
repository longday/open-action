package io.longday.openaction.nas

import io.longday.openaction.core.CameraFile
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NasDeliveryTest {
    private val stem = "DCIM/DJI_001/DJI_20270101000000_0001_D"
    private val file = CameraFile("$stem.MP4", "", storage = 1, sizeBytes = 999)
    private val delivery = NasDelivery("camera", file)

    @Test fun resolveUnlistedPreviewOnTheOriginalMountBeforeRelease() = runBlocking {
        val paths = mutableListOf<String>()
        delivery.start({ path ->
            paths.add(path)
            if (path.endsWith(".MP4")) 4000 else 272
        }) { batch ->
            assertEquals(listOf("/v2?storage=1&path=$stem.MP4", "/v2?storage=1&path=$stem.LRF"), paths)
            val job = batch.remaining.single()
            assertEquals(4000L, job.original.bytes)
            assertEquals(272L, job.proxyBytes)
            assertEquals("$stem.LRF", job.original.file.proxyPath)
        }
        assertEquals(NasDelivery.Stage.CONNECTING, delivery.stage)
        delivery.receiving()
        assertEquals(NasDelivery.Stage.RECEIVING, delivery.stage)
        delivery.finished(true)
        assertEquals(NasDelivery.Stage.SAVED, delivery.stage)
    }

    @Test fun badMetadataOrMissingLengthDoesNotReleaseCamera() {
        for (bad in listOf(file.copy(proxyPath = "DCIM/other.LRF"), file.copy(fileIndex = 5), file.copy(path = "../a.MP4"))) {
            assertThrows(IOException::class.java) {
                runBlocking { NasDelivery("camera", bad).start({ error("unsafe HEAD") }) { fail() } }
            }
        }
        for (suffix in listOf(".MP4", ".LRF")) {
            assertThrows(IOException::class.java) {
                runBlocking { delivery.start({ if (it.endsWith(suffix)) -1 else 1 }) { fail() } }
            }
            assertEquals(NasDelivery.Stage.INTERRUPTED, delivery.stage)
        }
    }

    @Test fun cancelOrReplaceSessionDuringMeasurementAllowsFreshStart() {
        assertThrows(CancellationException::class.java) {
            runBlocking { delivery.start({ throw CancellationException() }) { fail() } }
        }
        assertEquals(NasDelivery.Stage.INTERRUPTED, delivery.stage)
        assertThrows(IOException::class.java) {
            runBlocking { delivery.start({ 10 }) { throw IOException("session replaced") } }
        }
        assertEquals(NasDelivery.Stage.INTERRUPTED, delivery.stage)
        runBlocking { delivery.start({ 10 }) { assertFalse(it.complete) } }
        assertEquals(NasDelivery.Stage.CONNECTING, delivery.stage)
    }

    @Test fun explicitRetryRechecksLengthsAndCannotRepeatPublishedMedia() {
        val attempts = mutableListOf<NasBatch>()
        fun start(size: Long) = runBlocking { delivery.start({ size }) { attempts.add(it) } }
        start(10)
        assertThrows(IllegalStateException::class.java) { start(10) }
        delivery.receiving()
        delivery.finished(false)
        assertThrows(IOException::class.java) { start(11) }
        start(10)
        delivery.receiving()
        delivery.finished(true)
        assertThrows(IllegalStateException::class.java) { start(10) }
        assertEquals(2, attempts.size)
        assertNotSame(attempts.first(), attempts.last())
    }
}
