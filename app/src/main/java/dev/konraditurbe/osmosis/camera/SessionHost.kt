package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.core.CameraFile

internal interface WireLink {
    val log: (String) -> Unit
    fun sendDuml(set: Int, cmd: Int, payload: ByteArray, receiverType: Int, receiverId: Int, cmdType: Int = 2)
    fun sendAck()
    fun recvAll(durationMs: Long): List<ByteArray>
    fun findReply(datagrams: List<ByteArray>, set: Int, cmd: Int): ByteArray?
    fun findRespStatus(d: ByteArray, set: Int, id: Int): Int?
    fun ingestStatus(datagrams: List<ByteArray>)
    val playbackReported: Boolean?
}

internal interface SessionHost : WireLink {
    val keepAliveOn: Boolean
    val peerIp: String?
    var moreAvailable: Boolean
    fun openAndRegister(ip: String, subscribe: Boolean): Boolean
    fun syncTime()
    fun enterPlaybackConfirmed(): Boolean
    fun dropLiveSession()
    fun resumeKeepAlive()
    fun refreshSessionForWrite(what: String): Boolean
    fun runCommand(set: Int, cmd: Int, payload: ByteArray, receiverType: Int, receiverId: Int,
                   cmdType: Int = 2, replySet: Int = set, replyCmd: Int = cmd, timeoutMs: Long = 2500): ByteArray?
    fun runManifestQuery(payload: ByteArray, vararg primeFrames: ByteArray, timeoutMs: Long = 4000,
                         sdTransfer: ListTransfer? = null, internalTransfer: ListTransfer? = null): ByteArray?
    fun fetchFileList(ip: String): List<CameraFile>
    fun reportProgress(percent: Int)
}
