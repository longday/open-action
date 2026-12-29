package io.longday.openaction.nas

import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.CameraStatus
import io.longday.openaction.core.MediaSession
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CameraCleanupTest {
    @get:Rule val temp = TemporaryFolder()
    private val path = "DCIM/DJI_001/DJI_1_D.MP4"
    private val original = ByteArray(300_000) { (it * 31 / 7).toByte() }

    /** What each camera store serves, by index. */
    private val stores = mutableMapOf(0 to original)
    private var ranges = true
    private var broken: Int? = null
    private val server = ServerSocket(0).also { server ->
        thread(isDaemon = true) {
            while (true) {
                val socket = try { server.accept() } catch (_: java.io.IOException) { break }
                socket.use(::serve)
            }
        }
    }

    @After fun stop() = server.close()

    private fun serve(socket: Socket) {
        val lines = generateSequence { socket.getInputStream().readLineBytes().ifEmpty { null } }.toList()
        val (method, url) = lines.first().split(' ')
        val store = Regex("storage=(\\d)").find(url)!!.groupValues[1].toInt()
        val data = stores[store].takeIf { url.endsWith("path=$path") }
        val out = socket.getOutputStream()
        val range = lines.firstNotNullOfOrNull { Regex("Range: bytes=(\\d+)-(\\d+)").find(it) }?.groupValues?.drop(1)?.map { it.toInt() }
        when {
            store == broken -> out.write("HTTP/1.1 500 Error\r\nContent-Length: 0\r\n\r\n".toByteArray())
            data == null -> out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
            range != null && ranges -> {
                val part = data.copyOfRange(range[0], range[1] + 1)
                out.write("HTTP/1.1 206 Partial Content\r\nContent-Length: ${part.size}\r\n\r\n".toByteArray() + part)
            }
            else -> out.write("HTTP/1.1 200 OK\r\ncontent-length: ${data.size}\r\n\r\n".toByteArray() + if (method == "HEAD") ByteArray(0) else data)
        }
        out.flush()
    }

    private fun java.io.InputStream.readLineBytes(): String {
        val line = StringBuilder()
        while (true) {
            val next = read()
            if (next < 0 || next == '\n'.code) return line.toString().trimEnd('\r')
            line.append(next.toChar())
        }
    }

    private inner class Session(val pages: List<List<CameraFile>>, val status: Int? = 0) : MediaSession {
        override var onStatus: ((CameraStatus) -> Unit)? = null
        override var onFetchProgress: ((Int) -> Unit)? = null
        override val handshakeOk = true
        private var page = 0
        val deleted = mutableListOf<Long>()
        override val moreAvailable get() = page < pages.lastIndex
        override fun fetchFileList(ip: String) = pages[0]
        override fun fetchNextPage() = pages[++page]
        override fun startKeepAlive() = Unit
        override fun close() = Unit
        override fun deleteFiles(handles: List<Long>): Int? {
            deleted += handles
            return status
        }
    }

    private fun entry(handle: Long = 7, path: String = this.path, shared: Boolean = false) =
        CameraFile(path, "", handle = handle, handleShared = shared)

    private val copy by lazy {
        CameraCopy.of(Files.write(temp.newFile().toPath(), original), path, original.size.toLong())
    }

    private fun delete(session: Session): Boolean {
        val http = CameraHttp("camera") { object : Socket() {
            override fun connect(endpoint: java.net.SocketAddress?, timeout: Int) = super.connect(server.localSocketAddress.let {
                java.net.InetSocketAddress("127.0.0.1", server.localPort)
            }, timeout)
        } }
        return CameraCleanup(session, http).delete("camera", listOf(copy)) {}.isNotEmpty()
    }

    private fun kept(vararg files: CameraFile) {
        val session = Session(listOf(files.toList()))
        assertFalse(delete(session))
        assertTrue(session.deleted.isEmpty())
    }

    @Test fun matchingOriginalOnAnOlderPageIsTheOnlyOneDeleted() {
        val session = Session(listOf(listOf(entry(8, "DCIM/DJI_001/DJI_2_D.MP4")), listOf(entry())))
        assertTrue(delete(session))
        assertEquals(listOf(7L), session.deleted)
    }

    @Test fun missingOrAmbiguousEntryIsKept() {
        kept()
        kept(entry(8, "DCIM/DJI_001/DJI_2_D.MP4"))
        kept(entry(), entry(9))
        kept(entry(), entry(7, "DCIM/DJI_001/DJI_2_D.MP4"))
        kept(entry(shared = true))
        kept(entry(handle = 0))
    }

    @Test fun changedLengthOrContentIsKept() {
        stores[0] = original.copyOf(original.size - 1)
        kept(entry())
        for (at in listOf(0, original.size / 2, original.size - 1)) {
            stores[0] = original.copyOf().also { it[at]++ }
            kept(entry())
        }
    }

    @Test fun unreadableContentAndTwoStoresAreKept() {
        ranges = false
        kept(entry())
        ranges = true
        stores[1] = original
        kept(entry())
        stores.clear()
        kept(entry())
    }

    @Test fun storeThatFailsToAnswerIsNotAnEmptyStore() {
        broken = 1
        kept(entry())
        broken = null
        assertTrue(delete(Session(listOf(listOf(entry())))))
    }

    @Test fun unansweredDeleteIsNotRepeatedOrReported() {
        val session = Session(listOf(listOf(entry())), status = null)
        assertFalse(delete(session))
        assertEquals(listOf(7L), session.deleted)
    }

    @Test fun repeatedFileIsNeverOfferedForDeletion() {
        var saved = 0
        assertNull(copy.saveUnlessKnown("same", { "same" }) { saved++ })
        assertEquals(0, saved)
        assertSame(copy, copy.saveUnlessKnown("old", { "new" }) { saved++ })
        assertSame(copy, copy.saveUnlessKnown(null, { error("nothing to compare") }) { saved++ })
        assertEquals(2, saved)
    }

    @Test fun shortFileIsComparedWhole() {
        val small = byteArrayOf(1, 2, 3)
        val copy = CameraCopy.of(Files.write(temp.newFile().toPath(), small), path, 3)
        assertTrue(copy.matches { offset, size -> small.copyOfRange(offset.toInt(), offset.toInt() + size) })
        assertFalse(copy.matches { _, _ -> byteArrayOf(1, 2, 4) })
    }
}
