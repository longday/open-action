package dev.konraditurbe.osmosis.camera

import org.junit.Assert.*
import org.junit.Test

class DecodeLogCharacterizationTest {
    @Test fun `decode and split diagnostics match captures`() {
        for (name in captures) {
            val raw = capture(name)
            val lines = mutableListOf<String>()
            val decoder = ManifestDecoder(lines::add)
            decoder.decode(ListWire.manifestBytes(raw))
            ListingState(lines::add, decoder, { Pagination.PAGE_SIZE }, { false }).collectStores(raw)
            val expected = javaClass.classLoader!!.getResourceAsStream("manifests/golden-log/$name.log.txt")!!
                .bufferedReader().use { it.readLines() }
            val actual = lines.filter { it.startsWith("datalink:") }
            if (expected != actual) println("=== $name actual ===\n" + actual.joinToString("\n"))
            assertEquals(name, expected, actual)
        }
    }
}
