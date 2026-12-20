package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.net.DumlTransport.Companion.hex
import org.junit.Assert.*
import org.junit.Test

class ListWireTest {
    @Test fun `group request carries counter handle and count`() {
        assertArrayEquals(hex("4a002a10010000000000400010407800100100ffffffffffffffff000100000000000000000000010000"),
            ListWire.groupCmd(1, 0x40100040L, 120))
    }

    @Test fun `Nano counter one has only the start control frame`() {
        val raw = capture("nano_45.bin")
        assertTrue(ListWire.manifestBytes(raw, requestCtr = 1).isEmpty())
        assertTrue(ListWire.manifestBytes(raw, requestCtr = 2).isNotEmpty())
        assertEquals("ctr1={start=1} ctr2={data=17,end=12}", ListWire.chunkCensus(raw))
        assertEquals("4a040a00010000000000×1", ListWire.controlFrames(raw, 1))
    }
}
