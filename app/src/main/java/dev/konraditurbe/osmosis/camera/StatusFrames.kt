package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.duml.DjiCrc

internal object StatusFrames {
    /** Scan datagrams for DUML status frames (SOF 0x55; cmd set/id at header offsets 9/10) and decode. */
    inline fun forEachFrame(datagrams: List<ByteArray>, visit: (Int, Int, ByteArray) -> Unit) {
        for (d in datagrams) {
            var i = 0
            while (i + 11 <= d.size) {
                if ((d[i].toInt() and 0xFF) != 0x55) { i++; continue }
                val len = ((d[i + 1].toInt() and 0xFF) or ((d[i + 2].toInt() and 0xFF) shl 8)) and 0x3FF
                if (len < 13 || i + len > d.size) { i++; continue }
                // Verify the header CRC8 before believing this is a frame: a bare 0x55 scan happily
                // matches raw bytes inside the handshake/routing headers (e.g. the 0xB887 channel
                // constant), which invented a phantom "device 0x07/4 via 0xb8/87" in the log.
                if (DjiCrc.computeCrc8(d.copyOfRange(i, i + 3)) != (d[i + 3].toInt() and 0xFF)) { i++; continue }
                val set = d[i + 9].toInt() and 0xFF
                val id = d[i + 10].toInt() and 0xFF
                visit(set, id, d.copyOfRange(i + 11, i + len - 2))
                i += len
            }
        }
    }
}
