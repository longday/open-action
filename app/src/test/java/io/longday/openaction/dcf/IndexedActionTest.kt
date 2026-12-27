package io.longday.openaction.dcf

import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.previewCandidates
import io.longday.openaction.core.thumbUrlPath
import io.longday.openaction.core.urlPath
import io.longday.openaction.net.DumlTransport.Companion.hex
import io.longday.openaction.net.DumlTransport.Companion.u32le
import io.longday.openaction.net.HttpClient
import io.longday.openaction.ui.main.MediaStorageResolver
import org.junit.Assert.assertEquals
import org.junit.Test

class IndexedActionTest {
    // Synthetic MEDIA_PROTOCOL §1 records, not a capture. Vary the store bits of the documented
    // 0x640251 index. Neither the media type nor a segment offset is established by that layout.
    private fun pathlessFiles(): List<CameraFile> {
        val bytes = hex("03000000 cb000000") +
            hex("01000065 00000000 51026400").copyOf(65) +
            hex("02000065 00000000 51026440").copyOf(65) +
            hex("01000065 00000000 51026480").copyOf(65)
        val count = u32le(bytes, 0).toInt()
        val stride = requireNotNull(DcfRecords.strideFrom(count, u32le(bytes, 4).toInt()))
        assertEquals(DcfRecords.ACTION1_STRIDE, stride)
        return List(count) { i ->
            val offset = 8 + i * stride
            val index = u32le(bytes, offset + 8)
            CameraFile(path = "", thumbPath = "", fileIndex = index,
                storage = DcfIndex.storage(index), mtimeEpoch = u32le(bytes, offset))
        }
    }

    @Test fun `identical directory and file numbers on different stores survive sorting without mount probes`() {
        // A HEAD would fail at URL construction, before any network I/O.
        val resolver = MediaStorageResolver(HttpClient(ip = "localhost:invalid")) {
            error("An indexed list must not enter path-based storage resolution")
        }
        val files = resolver.applyStorageAndSort(pathlessFiles())
        assertEquals(listOf(1, 2, 0), files.map { it.storage })
        assertEquals(listOf(593, 593, 593), files.map { it.seq })
        assertEquals(listOf(
            "/v1?file_index=1080296017&file_subtype=0&file_seg_subindex=0",
            "/v1?file_index=2154037841&file_subtype=0&file_seg_subindex=0",
            "/v1?file_index=6554193&file_subtype=0&file_seg_subindex=0",
        ), files.map { it.urlPath() })
    }

    @Test fun `selected recording segment survives thumbnail proxy and original fallback independently of filename`() {
        val whole = pathlessFiles().last()
        val part = whole.copy(path = "DJI_0593.MP4", segSubIndex = 7)
        val original = "/v1?file_index=2154037841&file_subtype=0&file_seg_subindex=7"
        assertEquals(original, part.urlPath())
        assertEquals("/v1?file_index=2154037841&file_subtype=1&file_seg_subindex=7", part.thumbUrlPath())
        assertEquals(listOf("/v1?file_index=2154037841&file_subtype=18&file_seg_subindex=7", original),
            part.previewCandidates())
        assertEquals("/v1?file_index=2154037841&file_subtype=0&file_seg_subindex=0", whole.urlPath())
    }
}
