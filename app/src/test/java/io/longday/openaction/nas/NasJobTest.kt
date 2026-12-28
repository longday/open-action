package io.longday.openaction.nas

import io.longday.openaction.core.CameraFile
import org.junit.Assert.*
import org.junit.Test

class NasJobTest {
    private val stem = "DCIM/DJI_001/DJI_20250101000000_0001_D"

    private fun job(path: String = stem, proxy: String? = "$stem.LRF", bytes: Long = 90_244_458, sidecar: Long = 4_932_816): NasJob {
        val file = CameraFile("$path.MP4", "", proxyPath = proxy, sizeBytes = 1)
        return NasJob(NasOriginal(file, bytes), sidecar)
    }

    @Test fun selectedPairUsesRoundedKiBAndOneReceiverRelativeAlbum() {
        val text = String(job().encode()).replace("\\/", "/")
        assertEquals(
            """{"files":[{"type":2,"size":88130,"status":0,"srcFs":"DCIM/DJI_001","srcRemote":"DJI_20250101000000_0001_D.MP4","dstRemote":"DJI_20250101000000_0001_D.MP4","dstFs":"smb:/OpenAction/Action6/DJI_001"},""" +
                """{"type":2,"size":4818,"status":0,"srcFs":"DCIM/DJI_001","srcRemote":"DJI_20250101000000_0001_D.LRF","dstRemote":"DJI_20250101000000_0001_D.LRF","dstFs":"smb:/OpenAction/Action6/DJI_001"}],"extraData":{"productType":"223"}}""",
            text,
        )
    }

    @Test fun exactKiBDoesNotRoundUpAgain() {
        val text = String(job(bytes = 2048, sidecar = 1).encode())
        assertTrue(text.contains("\"size\":2,"))
        assertTrue(text.contains("\"size\":1,"))
    }

    @Test fun cannotRequestAnUnrelatedObjectOrInventACompanion() {
        assertThrows(IllegalArgumentException::class.java) { job(proxy = null) }
        assertThrows(IllegalArgumentException::class.java) { job(proxy = "$stem-other.LRF") }
        assertThrows(IllegalArgumentException::class.java) { job(sidecar = 0) }
        for (path in listOf("DCIM/DJI_001/../DJI_B", "DCIM/DJI_001/DJI_A\"B")) {
            assertThrows(IllegalArgumentException::class.java) { job(path, "$path.LRF") }
        }
    }
}
