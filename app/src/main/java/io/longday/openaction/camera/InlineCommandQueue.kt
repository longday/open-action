package io.longday.openaction.camera

import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentLinkedQueue

internal class InlineCommandQueue(
    private val link: SessionHost,
    private val stepTransfer: (ListTransfer, Int, ByteArray, Int) -> Boolean,
) {
    // ---- inline commands on the live session (#12) --------------------------------------------------
    // The keep-alive thread owns the socket, so a command that wants a reply can't just send + recv on
    // another thread (it would race the keep-alive's recv). Instead the caller QUEUES the command and the
    // keep-alive loop sends it, then captures its reply from the same recv loop — one long-lived, in-
    // sequence session, no fresh re-registration. Works only because the r8-9 seq fix keeps writes in-window.
    private class PendingCmd(
        val set: Int, val cmd: Int, val payload: ByteArray,
        val rType: Int, val rId: Int, val cType: Int,
        val replySet: Int, val replyCmd: Int, val deadlineMs: Long,
        val primeFrames: List<ByteArray> = emptyList(),  // extra frames, one per tick after the query (stream priming)
        val stream: Boolean = false,        // true = collect the 0x00/0x27 manifest stream until it settles
        val sdTransfer: ListTransfer? = null,       // set = the query is an SD list: release its transfer first, then prime
        val internalTransfer: ListTransfer? = null, // set with it: the last prime frame is the internal query, and the
                                                    // page is over when this transfer is released
    ) {
        val blob = ByteArrayOutputStream()   // raw datagrams for a stream query
        @Volatile var reply: ByteArray? = null
        @Volatile var done = false
        var ticks = 0; var lastCount = -1; var stable = 0
        var primeFrom = 0                   // the tick the prime frames follow: 0, or the SD release's
        var internalAskedAt = -1            // the tick the internal query went out, and where its frames
        var internalFrom = 0                // start in [blob]
    }
    private val cmdQueue = ConcurrentLinkedQueue<PendingCmd>()
    @Volatile private var awaitingCmd: PendingCmd? = null   // in flight, session-thread owned

    /**
     * Run a command INLINE on the live keep-alive session and return its reply payload (bytes after the
     * DUML header, before the CRC), or null on timeout. Blocking; call off the UI thread. Returns null
     * immediately if the keep-alive isn't running, so callers can fall back to a fresh session.
     */
    fun runCommand(
        set: Int, cmd: Int, payload: ByteArray, receiverType: Int, receiverId: Int,
        cmdType: Int = 2, replySet: Int = set, replyCmd: Int = cmd, timeoutMs: Long = 2500,
    ): ByteArray? {
        if (!link.keepAliveOn) return null
        val c = PendingCmd(set, cmd, payload, receiverType, receiverId, cmdType, replySet, replyCmd,
            System.currentTimeMillis() + timeoutMs)
        cmdQueue.add(c)
        while (!c.done && System.currentTimeMillis() < c.deadlineMs + 600) runCatching { Thread.sleep(30) }
        return c.reply
    }

    /**
     * Run a manifest-stream query (group-expand / pagination) INLINE on the live session: send [payload],
     * then [primeFrames] one tick later, collect the `0x00/0x27` stream until the file count settles, and return
     * the raw blob (feed to `manifestBytes` + `decodeManifest`). Null if the keep-alive isn't running.
     */
    fun runManifestQuery(
        payload: ByteArray, vararg primeFrames: ByteArray, timeoutMs: Long = 4000,
        sdTransfer: ListTransfer? = null, internalTransfer: ListTransfer? = null,
    ): ByteArray? {
        // Completion is decided on the keep-alive tick: the camera's own `end` frame for every counter it
        // opened, else the path count sitting still for ListTransfer.STREAM_QUIET_TICKS, else [timeoutMs] — and a
        // deadline hit hands back whatever arrived, which the page step then checks for truncation.
        //
        // With [sdTransfer], [payload] is the SD list query and the last prime frame the internal one. The
        // SD transfer is released when its answer is in ([stepTransfer]), the prime frames follow that
        // release one per tick, and the page is over when the internal transfer is released in turn —
        // not on an end frame, which an Action 6 raises before the data. Without [sdTransfer] the prime
        // frames go out one per tick straight after the query.
        if (!link.keepAliveOn) return null
        val c = PendingCmd(0x00, 0x26, payload, 0x01, 0, 2, 0x00, 0x27,
            System.currentTimeMillis() + timeoutMs, primeFrames = primeFrames.toList(), stream = true,
            sdTransfer = sdTransfer, internalTransfer = internalTransfer)
        cmdQueue.add(c)
        while (!c.done && System.currentTimeMillis() < c.deadlineMs + 600) runCatching { Thread.sleep(30) }
        return c.reply
    }

    fun service(datagrams: List<ByteArray>) {
        awaitingCmd?.let { c ->
            if (c.stream) {
                for (r in datagrams) c.blob.write(r)
                c.ticks++
                val sd = c.sdTransfer
                val internal = c.internalTransfer
                if (sd != null && !sd.released) {           // hold the prime frames for the SD release
                    if (stepTransfer(sd, c.ticks, c.blob.toByteArray(), 0)) c.primeFrom = c.ticks
                } else if (c.ticks - c.primeFrom in 1..c.primeFrames.size) {  // then one prime frame per tick
                    link.sendDuml(c.set, c.cmd, c.primeFrames[c.ticks - c.primeFrom - 1], receiverType = c.rType, receiverId = c.rId, cmdType = c.cType)
                    if (c.ticks - c.primeFrom == c.primeFrames.size) {       // that was the internal query
                        c.internalAskedAt = c.ticks; c.internalFrom = c.blob.size()
                    }
                } else if (internal != null && c.internalAskedAt >= 0) {
                    val raw = c.blob.toByteArray()
                    if (stepTransfer(internal, c.ticks - c.internalAskedAt, raw, c.internalFrom)) {
                        c.reply = raw; c.done = true; awaitingCmd = null
                    }
                }
                val cnt = ListWire.distinctPaths(c.blob.toByteArray())
                // First choice: the camera closed every answer it opened (`4A 03` end frame per
                // counter). Second: the count has not moved for ListTransfer.STREAM_QUIET_TICKS. The old
                // 2-tick (400 ms) quiet test fired inside a mid-stream pause and returned a
                // page missing its last chunks — the oldest records — which the short-page
                // rule then read as the end of the library.
                // Those two tests are for the other stream queries (group expand). A list page
                // ends on its internal transfer above: an end frame is no proof of an answer.
                val allSent = internal == null && c.ticks >= c.primeFrom + c.primeFrames.size + 1
                if (c.done) {
                    // the internal transfer closed the page on this tick
                } else if (allSent && cnt > 0 && ListWire.streamsEnded(c.blob.toByteArray())) {
                    c.reply = c.blob.toByteArray(); c.done = true; awaitingCmd = null
                } else if (allSent && cnt > 0 && cnt == c.lastCount) {
                    if (++c.stable >= ListTransfer.STREAM_QUIET_TICKS) { c.reply = c.blob.toByteArray(); c.done = true; awaitingCmd = null }
                } else c.stable = 0
                c.lastCount = cnt
                if (!c.done && System.currentTimeMillis() > c.deadlineMs) {
                    link.log("datalink: manifest stream deadline after ${c.ticks} ticks, $cnt paths — reply may be truncated")
                    c.reply = c.blob.toByteArray(); c.done = true; awaitingCmd = null
                }
            } else {
                val r = link.findReply(datagrams, c.replySet, c.replyCmd)
                if (r != null) { c.reply = r; c.done = true; awaitingCmd = null }
                else if (System.currentTimeMillis() > c.deadlineMs) { c.done = true; awaitingCmd = null }
            }
        }
    }

    fun dispatchNext() {
        if (awaitingCmd == null) cmdQueue.poll()?.let { c ->
            awaitingCmd = c
            link.sendDuml(c.set, c.cmd, c.payload, receiverType = c.rType, receiverId = c.rId, cmdType = c.cType)
        }
    }
}
