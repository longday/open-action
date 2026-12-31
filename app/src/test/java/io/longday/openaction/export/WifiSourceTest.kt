package io.longday.openaction.export

import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.CameraStatus
import io.longday.openaction.core.MediaSession
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class WifiSourceTest {
    private val path = "DCIM/DJI_001/DJI_20260101000000_0001_D.MP4"
    private val original = ByteArray(300_000) { (it * 31 / 7).toByte() }

    /** Files of each camera store. */
    private val files = hashMapOf((0 to path) to original)
    private val broken = HashSet<Pair<Int, String>>()
    private var ranges = true
    private val server = ServerSocket(0).also { server ->
        thread(isDaemon = true) {
            while (true) {
                val socket = try { server.accept() } catch (_: IOException) { break }
                socket.use(::serve)
            }
        }
    }

    @After fun stop() = server.close()

    private fun serve(socket: Socket) {
        val lines = socket.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
        val (method, url) = lines.first().split(' ')
        val key = Regex("storage=(\\d)&path=(.*)").find(url)!!.destructured.let { (store, path) -> store.toInt() to path }
        val data = files[key]
        val range = lines.firstNotNullOfOrNull { Regex("Range: bytes=(\\d+)-(\\d+)").find(it) }?.groupValues?.drop(1)?.map { it.toInt() }
        val out = socket.getOutputStream()
        when {
            key in broken -> out.write("HTTP/1.1 500 Error\r\nContent-Length: 0\r\n\r\n".toByteArray())
            data == null -> out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
            range != null && ranges -> {
                val part = data.copyOfRange(range[0], minOf(range[1] + 1, data.size))
                out.write("HTTP/1.1 206 Partial Content\r\nContent-Length: ${part.size}\r\n\r\n".toByteArray() + part)
            }
            else -> out.write("HTTP/1.1 200 OK\r\ncontent-length: ${data.size}\r\n\r\n".toByteArray() + if (method == "HEAD") ByteArray(0) else data)
        }
        out.flush()
    }

    private inner class Session(val older: List<List<CameraFile>> = emptyList(), val endless: Boolean = false) : MediaSession {
        override var onStatus: ((CameraStatus) -> Unit)? = null
        override var onFetchProgress: ((Int) -> Unit)? = null
        override var recording = false
        override var onRecording: (() -> Unit)? = null
        override val handshakeOk = true
        private var page = 0
        val deleted = ArrayList<Long>()
        var status: Int? = 0
        override var listingGap = false
        /** Pages the camera does not answer. */
        var silent = 0
        var groupTries = 0
        var groupsAfter = 0
        override val moreAvailable get() = endless || page < older.size
        override fun fetchFileList(ip: String) = error("already listed")
        override fun fetchNextPage() = if (silent-- > 0) emptyList() else older.getOrElse(page++) { emptyList() }
        override fun startKeepAlive() = Unit
        override fun close() = Unit
        override fun expandBurstGroup(lead: CameraFile) =
            if (lead.isBurst && groupTries++ >= groupsAfter) listOf(lead, lead.copy(path = lead.path.replace("_001.", "_002."))) else listOf(lead)
        override fun deleteFiles(handles: List<Long>): Int? {
            deleted += handles
            return status
        }
    }

    private fun entry(handle: Long = 7, path: String = this.path, shared: Boolean = false) =
        CameraFile(path, "", handle = handle, handleShared = shared)

    private fun source(session: Session, vararg first: CameraFile) = WifiSource(session, first.toList(), CameraHttp("camera") {
        object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) =
                super.connect(InetSocketAddress("127.0.0.1", server.localPort), timeout)
        }
    }, { it }, {})

    private fun handles(session: Session, vararg first: CameraFile) = source(session, *first).list {}.clips.map { it.handle }

    @Test fun olderPagesAreListedWithExactSizes() {
        val other = "DCIM/DJI_001/DJI_20260102000000_0002_D.MP4"
        files[0 to other] = ByteArray(5)
        val listing = source(Session(listOf(listOf(entry()))), entry(8, other)).list {}
        assertEquals(listOf(other to 5L, path to 300_000L), listing.clips.map { it.path to it.bytes })
        assertEquals(listOf(8L, 7L), listing.clips.map { it.handle })
    }

    @Test fun unansweredPageIsAskedAgainAndNeverTakenForTheEnd() {
        val other = "DCIM/DJI_001/DJI_20260102000000_0002_D.MP4"
        files[0 to other] = ByteArray(5)
        fun listing(silent: Int) = source(Session(listOf(listOf(entry()))).also { it.silent = silent }, entry(8, other)).list {}
        assertEquals(2 to true, listing(2).let { it.clips.size to it.complete })
        val partial = listing(3)
        assertEquals(1 to false, partial.clips.size to partial.complete)
        assertEquals(0L, partial.clips.single().handle)
        assertFalse(source(Session().also { it.listingGap = true }, entry()).list {}.complete)
    }

    @Test fun groupListedAsOneFrameIsCheckedOnTheCamera() {
        val lead = "DCIM/DJI_001/DJI_20260101000000_0002_D_001.JPG"
        files[0 to lead] = ByteArray(5)
        fun listing(after: Int) = source(Session().also { it.groupsAfter = after }, entry(8, lead)).list {}.let { it.clips.size to it.complete }
        assertEquals(1 to true, listing(9))
        files[0 to lead.replace("_001.", "_002.")] = ByteArray(6)
        assertEquals(2 to true, listing(1))
        assertEquals(1 to false, listing(9))
        // An ordinary file listed before the group must stay on the camera too.
        val session = Session().also { it.groupsAfter = 9 }
        val source = source(session, entry(), entry(8, lead))
        val clips = source.list {}.clips
        assertEquals(listOf(path, lead), clips.map { it.path })
        assertTrue(clips.none { source.delete(it) })
        assertTrue(session.deleted.isEmpty())
    }

    @Test fun onlyAnUnambiguousEntryMayBeDeleted() {
        assertEquals(listOf(7L), handles(Session(), entry()))
        assertEquals(listOf(0L), handles(Session(), entry(shared = true)))
        files[0 to "DCIM/b.MP4"] = ByteArray(5)
        assertEquals(listOf(0L, 0L), handles(Session(), entry(), entry(7, "DCIM/b.MP4")))
        // The rest of the list could repeat the handle.
        assertEquals(listOf(0L), handles(Session(endless = true), entry()))
    }

    @Test fun groupsAndCompanionFilesAreMovedButNotDeleted() {
        val lead = "DCIM/DJI_001/DJI_20260101000000_0002_D_001.JPG"
        files[0 to lead] = ByteArray(5)
        files[0 to lead.replace("_001.", "_002.")] = ByteArray(6)
        files[0 to path.replace("MP4", "WAV")] = ByteArray(7)
        val clips = source(Session(), entry(8, lead), entry()).list {}.clips
        assertEquals(listOf(5L, 6L, 300_000L, 7L), clips.map { it.bytes })
        assertTrue(clips.all { it.handle == 0L })
        // A companion that may exist but was not reported still protects the file.
        broken += 0 to path.replace("MP4", "WAV")
        assertEquals(listOf(0L), handles(Session(), entry()))
    }

    @Test fun fileWithoutSizeIsReportedAndPreviewIsIgnored() {
        broken += 0 to path
        val listing = source(Session(), entry(), entry(8, path.replace("MP4", "LRF"))).list {}
        assertTrue(listing.clips.isEmpty())
        assertEquals(1, listing.unreadable)
    }

    @Test fun listingTellsHowManyFilesAreChecked() {
        val seen = ArrayList<Pair<Int, Int>>()
        source(Session(), entry(), entry(8, path.replace("0001", "0002"))).list(progress = { checked, all -> seen += checked to all }) {}
        assertEquals(listOf(0 to 2, 1 to 2), seen)
    }

    @Test fun copyContinuesFromTheOffsetOfTheSameFile() {
        val source = source(Session(), entry())
        val clip = source.list {}.clips.single()
        val out = ByteArrayOutputStream()
        source.copy(clip, 100_000) { buffer, count -> out.write(buffer, 0, count) }
        assertArrayEquals(original.copyOfRange(100_000, original.size), out.toByteArray())
        assertArrayEquals(original.copyOfRange(10, 30), source.read(clip, 10, 20))
        files[0 to path] = original.copyOf(200_000)
        assertThrows(IOException::class.java) { source.copy(clip, 100_000) { _, _ -> } }
        ranges = false
        assertThrows(IOException::class.java) { source.read(clip, 10, 20) }
    }

    @Test fun deletionNeedsExactlyOneStoredFile() {
        val session = Session()
        val source = source(session, entry())
        val clip = source.list {}.clips.single()
        files[1 to path] = original
        assertFalse(source.delete(clip))
        files -= 1 to path
        broken += 1 to path
        assertThrows(IOException::class.java) { source.delete(clip) }
        broken.clear()
        assertTrue(session.deleted.isEmpty())
        assertTrue(source.delete(clip))
        assertEquals(listOf(7L), session.deleted)
        session.status = null
        assertFalse(source.delete(clip))
    }

    @Test fun recordingIsReportedAlsoWhenItStartedEarlier() = runBlocking {
        val session = Session()
        val source = source(session, entry())
        assertNull(withTimeoutOrNull(50) { source.recording() })
        session.onRecording!!()
        withTimeout(1000) { source.recording() }
        withTimeout(1000) { source(Session().apply { recording = true }, entry()).recording() }
    }

    @Test fun lostNetworkIsNeverUsedAgain() {
        val source = source(Session(), entry())
        val clip = source.list {}.clips.single()
        source.lost = true
        assertThrows(SourceLost::class.java) { source.read(clip, 0, 5) }
        assertThrows(SourceLost::class.java) { source.delete(clip) }
        assertThrows(SourceLost::class.java) { source.list {} }
    }

    @Test fun previewsAreListedWithTheirOriginalAndKeptOnRequest() {
        val photo = "DCIM/DJI_001/DJI_20260102000000_0002_D.JPG"
        val preview = path.replace("MP4", "LRF")
        files[0 to photo] = ByteArray(5)
        files[0 to preview] = ByteArray(6)
        val session = Session()
        val source = source(session, entry(), entry(8, photo))
        assertEquals(listOf(path, photo), source.list {}.clips.map { it.path })
        val clips = source.list(previews = true) {}.clips
        assertEquals(listOf(path, preview, photo), clips.map { it.path })
        assertEquals(listOf(null, clips[0].location, null), clips.map { it.previewOf })
        assertEquals("DJI_20260101000000_0001_D_preview.mp4", clips[1].name)
        // The camera would delete the preview together with the video.
        assertFalse(source.delete(clips[0], preview = false))
        assertFalse(source.delete(clips[1]))
        assertTrue(session.deleted.isEmpty())
        assertTrue(source.delete(clips[2], preview = false))
        assertTrue(source.delete(clips[0]))
        assertEquals(listOf(8L, 7L), session.deleted)
    }

    @Test fun aPreviewTheCameraDidNotReportStillProtectsItsVideo() {
        broken += 0 to path.replace("MP4", "LRF")
        val session = Session()
        val source = source(session, entry())
        val listing = source.list(previews = true) {}
        assertEquals(1 to 1, listing.clips.size to listing.unreadable)
        assertFalse(source.delete(listing.clips.single(), preview = false))
        assertTrue(session.deleted.isEmpty())
    }
}
