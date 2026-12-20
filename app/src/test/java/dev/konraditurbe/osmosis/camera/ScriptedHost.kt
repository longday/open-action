package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.core.CameraFile
import dev.konraditurbe.osmosis.duml.DjiMessage
import dev.konraditurbe.osmosis.net.DumlTransport

internal fun reply(set: Int, cmd: Int, payload: ByteArray) =
    DjiMessage(1, 1, (2 shl 5) or (set shl 8) or (cmd shl 16), payload).encode()

internal fun ByteArray.hexString() = joinToString("") { "%02x".format(it) }

internal fun listFrames(name: String): List<ByteArray> {
    val bytes = capture(name)
    return buildList {
        ListWire.forEachListFrame(bytes) { payload ->
            val start = payload - 11
            val size = (bytes[start + 1].toInt() and 255) or ((bytes[start + 2].toInt() and 3) shl 8)
            add(bytes.copyOfRange(start, start + size))
        }
    }
}

internal data class Send(val set: Int, val cmd: Int, val hex: String, val receiverType: Int = 1,
                         val receiverId: Int = 0, val cmdType: Int = 2)

internal class ScriptedHost : SessionHost {
    val lines = mutableListOf<String>()
    override val log: (String) -> Unit = { lines.add(it) }
    override var keepAliveOn = true
    override val peerIp = "192.0.2.1"
    override var moreAvailable = false
    override var playbackReported: Boolean? = null
    val events = mutableListOf<Any>()
    val sends get() = events.filterIsInstance<Send>()
    val commands = mutableListOf<Pair<Send, Long>>()
    val replies = ArrayDeque<ByteArray?>()
    val batches = ArrayDeque<List<ByteArray>>()
    var manifest: ByteArray? = null
    var files = emptyList<CameraFile>()
    var register: () -> Boolean = { true }
    var reportAfterSends: Int? = null
    val drops get() = events.count { it == "drop" }
    val resumes get() = events.count { it == "resume" }
    val refreshes get() = events.count { it is String && it.startsWith("refresh:") }

    override fun sendDuml(set: Int, cmd: Int, payload: ByteArray, receiverType: Int, receiverId: Int, cmdType: Int) {
        events.add(Send(set, cmd, payload.hexString(), receiverType, receiverId, cmdType))
    }

    override fun sendAck() { events.add("ack") }
    override fun recvAll(durationMs: Long): List<ByteArray> {
        events.add("recv:$durationMs")
        val batch = batches.removeFirstOrNull().orEmpty()
        if (batch.isEmpty()) Thread.sleep(5)
        return batch
    }

    override fun findReply(datagrams: List<ByteArray>, set: Int, cmd: Int) = DumlTransport.findReply(datagrams, set, cmd)
    override fun findRespStatus(d: ByteArray, set: Int, id: Int) = DumlTransport.findRespStatus(d, set, id)
    override fun ingestStatus(datagrams: List<ByteArray>) {
        if (reportAfterSends != null && sends.size == reportAfterSends) playbackReported = true
    }

    override fun openAndRegister(ip: String, subscribe: Boolean): Boolean {
        events.add("open:$ip:$subscribe")
        return register()
    }
    override fun syncTime() { events.add("sync") }
    override fun enterPlaybackConfirmed(): Boolean { events.add("enter"); return true }
    override fun dropLiveSession() { events.add("drop"); keepAliveOn = false }
    override fun resumeKeepAlive() { events.add("resume"); keepAliveOn = true }
    override fun refreshSessionForWrite(what: String): Boolean { events.add("refresh:$what"); return false }
    override fun reportProgress(percent: Int) { events.add("progress:$percent") }
    override fun fetchFileList(ip: String): List<CameraFile> { events.add("list:$ip"); return files }

    override fun runCommand(set: Int, cmd: Int, payload: ByteArray, receiverType: Int, receiverId: Int,
                            cmdType: Int, replySet: Int, replyCmd: Int, timeoutMs: Long): ByteArray? {
        val send = Send(set, cmd, payload.hexString(), receiverType, receiverId, cmdType)
        commands.add(send to timeoutMs)
        events.add(send)
        return replies.removeFirstOrNull()
    }

    override fun runManifestQuery(payload: ByteArray, vararg primeFrames: ByteArray, timeoutMs: Long,
                                  sdTransfer: ListTransfer?, internalTransfer: ListTransfer?): ByteArray? {
        sendDuml(0, 0x26, payload, 1, 0)
        for (prime in primeFrames) sendDuml(0, 0x26, prime, 1, 0)
        return manifest
    }
}
