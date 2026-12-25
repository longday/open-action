package io.longday.openaction.camera

import io.longday.openaction.core.CameraFile
import org.junit.Assert.*
import org.junit.Test

class MediaOpsTest {
    private val host = ScriptedHost()
    private val ops = MediaOps(host)
    private val handle = 0x40100040L
    private val handles = listOf(handle)
    private val playback = Send(2, 12, "01010001")

    private fun commandReply(status: Int) {
        host.replies.add(null) // playback
        host.replies.add(byteArrayOf(status.toByte(), 0))
    }

    @Test fun `inline writes refresh first and advance independent counters`() {
        commandReply(0)
        assertEquals(0, ops.deleteFiles(handles))
        assertEquals("refresh:delete", host.events.first())
        assertEquals(listOf(playback to 1500L,
            Send(0, 0x28, MediaCommands.deletePayload(handles, 1).hexString()) to 10000L), host.commands)
        commandReply(0)
        assertTrue(ops.setFavorite(handle, true))
        assertEquals(Send(2, 0xbf, MediaCommands.favoritePayload(handle, 1, true).hexString()), host.sends.last())
        commandReply(0xd6)
        assertEquals(0xd6, ops.deleteFiles(handles))
        assertEquals(Send(0, 0x28, MediaCommands.deletePayload(handles, 2).hexString()), host.sends.last())
        commandReply(0)
        assertTrue(ops.setFavorite(handle, false))
        assertEquals(Send(2, 0xbf, MediaCommands.favoritePayload(handle, 2, false).hexString()), host.sends.last())
        assertEquals(4, host.refreshes)
        assertEquals(0, host.drops)
    }

    @Test fun `missing delete reply verifies once without resending`() {
        val survivor = CameraFile("a.MP4", "", handle = handle)
        for ((list, status) in listOf(listOf(survivor.copy(handle = 7)) to 0, listOf(survivor) to null,
            listOf(survivor.copy(handle = 0, recoveredPath = true)) to null,
            listOf(CameraFile("still.JPG", "")) to 0,
            emptyList<CameraFile>() to null)) {
            val script = ScriptedHost()
            script.files = list
            assertEquals(status, MediaOps(script).deleteFiles(handles))
            assertEquals(1, script.commands.count { it.first.set == 0 && it.first.cmd == 0x28 })
            assertEquals(1, script.sends.count { it.set == 0 && it.cmd == 0x28 })
            assertEquals(listOf("drop", "list:${script.peerIp}", "resume"), script.events.takeLast(3))
        }
    }

    @Test fun `rejected favourite re-registers and consumes next counter`() {
        for (status in listOf(0, 1)) {
            val script = ScriptedHost()
            script.replies.add(null)
            script.replies.add(byteArrayOf(1))
            script.batches.add(emptyList())
            script.batches.add(listOf(reply(2, 0xbf, byteArrayOf(status.toByte()))))
            assertEquals(status == 0, MediaOps(script).setFavorite(handle, true))
            assertEquals(listOf(playback, Send(2, 0xbf, MediaCommands.favoritePayload(handle, 1, true).hexString()),
                playback, Send(2, 0xbf, MediaCommands.favoritePayload(handle, 2, true).hexString())), script.sends)
            assertEquals(1, script.drops)
            assertEquals(1, script.resumes)
        }
    }

    @Test fun `highlights skip invalid handles and preserve an unanswered live session`() {
        assertTrue(ops.getHighlights(0).isEmpty())
        assertTrue(host.events.isEmpty())
        assertTrue(ops.getHighlights(handle).isEmpty())
        assertEquals(listOf(Send(2, 0xff, "402f00010b000000400010400000")), host.events)
    }

    @Test fun `highlight diagnostics distinguish rejection and short replies from zero marks`() {
        for ((payload, diagnostic) in listOf(
            byteArrayOf() to "bytes=0 status=unknown count=unknown decoded=0",
            byteArrayOf(0xd6.toByte()) to "bytes=1 status=214 count=unknown decoded=0",
            ByteArray(13) to "bytes=13 status=0 count=unknown decoded=0",
            ByteArray(15) to "bytes=15 status=0 count=0 decoded=0",
            ByteArray(13) + byteArrayOf(2, 0, 0, 42) to "bytes=17 status=0 count=2 decoded=0",
        )) {
            host.replies.add(payload)
            assertTrue(ops.getHighlights(handle).isEmpty())
            assertTrue(host.lines.last().contains(diagnostic))
        }
    }

    @Test fun `fresh highlights enter playback and decode the reply`() {
        host.keepAliveOn = false
        host.batches.add(emptyList())
        host.batches.add(listOf(reply(2, 0xff, ByteArray(13) + byteArrayOf(1, 0, 0, 42, 0, 0, 0))))
        assertEquals(listOf(42), ops.getHighlights(handle))
        assertTrue(host.lines.last().contains("bytes=20 status=0 count=1 decoded=1 [42]"))
        assertEquals(listOf("drop", "open:${host.peerIp}:false"), host.events.take(2))
        assertEquals(listOf(playback, Send(2, 0xff, "402f00010b000000400010400000")), host.sends)
        assertEquals(1, host.resumes)
    }
}
