package dev.konraditurbe.osmosis.camera

import org.junit.Assert.*
import org.junit.Test

class FlatManifestScrapeTest {
    @Test fun `fallback joins path thumb and proxy by base`() {
        val base = "DJI_20260721121344_0015_D"
        val bytes = "DCIM/DJI_001/$base $base.LRF $base.MP4 MISC/THM/DJI_002/$base".toByteArray()
        val scrape = FlatManifestScrape({})
        val file = scrape.parseFlat(bytes).single()
        assertEquals("DCIM/DJI_001/$base.MP4", file.path)
        assertEquals("MISC/THM/DJI_002/$base.scr", file.thumbPath)
        assertEquals("DCIM/DJI_001/$base.LRF", file.proxyPath)
        assertEquals(0, file.storage)
        assertTrue(scrape.parseFlat("$base.MP4".toByteArray()).isEmpty())
    }
}
