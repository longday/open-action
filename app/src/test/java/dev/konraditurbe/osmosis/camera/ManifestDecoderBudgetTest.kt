package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.core.FileLog
import org.junit.Assert.*
import org.junit.Test

class ManifestDecoderBudgetTest {
    @Test fun `disabled file logging preserves the dump budget`() {
        assertFalse(FileLog.isOn())
        val lines = mutableListOf<String>()
        val decoder = ManifestDecoder(lines::add)
        val budget = decoder.dumpBudgetBytes
        decoder.dumpManifest(ByteArray(1000))
        assertTrue(lines.isEmpty())
        assertEquals(budget, decoder.dumpBudgetBytes)
        assertTrue(decoder.decode(byteArrayOf()).isEmpty())
    }
}
