package io.longday.openaction.camera

import android.os.SystemClock
import io.longday.openaction.core.CameraFile
import io.longday.openaction.net.DumlSession
import java.io.IOException
import java.util.TimeZone

/**
 * A media session with an **Osmo camera** — registration, the CompositePack media list (`0x00/0x26`)
 * and every per-file command (delete, favourite, burst expand, highlights).
 *
 * This is the path `main` has always taken and the one every camera in the app uses. A drone shares
 * only the handshake in [DumlSession] and diverges completely after it — see
 * [DroneSession][io.longday.openaction.drone.DroneSession].
 *
 * The datalink UDP [port] differs by camera family:
 *  - Osmo 360 / Nano / Pocket 3 = 9004, and need a TCP-7001 poke to arm it (`tcpPoke` = true).
 *  - Xtra Edge Pro (= DJI Action 5 Pro) = 10004, no poke (discovered via pcap; undocumented).
 *
 * After [fetchFileList] the socket stays OPEN: the Action 5 tears down its WiFi AP the instant the
 * datalink goes idle, so call [startKeepAlive] to hold it up during browse/download, then [close].
 * Blocking; call on a background thread. The process must already be bound to the camera network.
 *
 * Where things live:
 * - [SessionFrames] registration, [StatusFrames] status scanning, [PlaybackMode] mode changes.
 * - [SessionHost] / [WireLink] socket access, [InlineCommandQueue] keep-alive dispatch.
 * - [MediaListing] list and group flows, [ListWire] frames, [ListTransfer] release and proceed.
 * - [ListingState] per-session cursors and split, [Pagination] page rules.
 * - [ManifestDecoder] handle fitting and dumps, [RecordReader] CompositePack fields,
 *   [FlatManifestScrape] fallback.
 * - [MediaOps] file operations, [MediaCommands] their payloads and replies.
 */
class CameraSession(
    log: (String) -> Unit,
    port: Int = 9004,
    tcpPoke: Boolean = true,
) : DumlSession(log, port, tcpPoke, isDrone = false) {

    /** Whether the camera accepted the phone's time. Called on a worker thread for every answer, and with false when the first request got none. */
    @Volatile internal var onClock: ((Boolean) -> Unit)? = null

    private val host: SessionHost = object : SessionHost {
        override val log get() = this@CameraSession.log
        override val playbackReported get() = this@CameraSession.playbackReported
        override val keepAliveOn get() = this@CameraSession.keepAliveOn
        override val peerIp get() = tx.peerIp
        override var moreAvailable: Boolean
            get() = this@CameraSession.moreAvailable
            set(value) { this@CameraSession.moreAvailable = value }

        override fun sendDuml(set: Int, cmd: Int, payload: ByteArray, receiverType: Int, receiverId: Int, cmdType: Int) =
            this@CameraSession.sendDuml(set, cmd, payload, receiverType, receiverId, cmdType)
        override fun sendAck() = this@CameraSession.sendAck()
        override fun recvAll(durationMs: Long) = this@CameraSession.recvAll(durationMs)
        override fun findReply(datagrams: List<ByteArray>, set: Int, cmd: Int) =
            this@CameraSession.findReply(datagrams, set, cmd)
        override fun findRespStatus(d: ByteArray, set: Int, id: Int) = this@CameraSession.findRespStatus(d, set, id)
        override fun ingestStatus(datagrams: List<ByteArray>) = parseStatus(datagrams)
        override fun reportProgress(percent: Int) { onFetchProgress?.invoke(percent) }
        override fun openAndRegister(ip: String, subscribe: Boolean) = this@CameraSession.openAndRegister(ip, subscribe)
        override fun syncTime() = this@CameraSession.syncTime()
        override fun enterPlaybackConfirmed(): Boolean = playback.enterConfirmed()
        override fun refreshSessionForWrite(what: String) = this@CameraSession.refreshSessionForWrite(what)
        override fun fetchFileList(ip: String): List<CameraFile> = this@CameraSession.fetchFileList(ip)

        override fun dropLiveSession() {
            this@CameraSession.keepAliveOn = false
            Thread.sleep(600)
            tx.close()
        }

        override fun resumeKeepAlive() {
            if (tx.isOpen) runCatching { startKeepAlive() }
        }

        override fun runCommand(set: Int, cmd: Int, payload: ByteArray, receiverType: Int, receiverId: Int,
                                cmdType: Int, replySet: Int, replyCmd: Int, timeoutMs: Long): ByteArray? =
            this@CameraSession.runCommand(set, cmd, payload, receiverType, receiverId, cmdType, replySet, replyCmd, timeoutMs)

        override fun runManifestQuery(payload: ByteArray, vararg primeFrames: ByteArray, timeoutMs: Long,
                                      sdTransfer: ListTransfer?, internalTransfer: ListTransfer?): ByteArray? =
            inline.runManifestQuery(payload, *primeFrames, timeoutMs = timeoutMs,
                sdTransfer = sdTransfer, internalTransfer = internalTransfer)
    }

    private val playback = PlaybackMode(host)
    private val decoder = ManifestDecoder(log)
    private val state = ListingState(log, decoder, ::pageSizeNow, { debugPageForce }, { debugPageSize > 0 })
    private val listing = MediaListing(host, decoder, state)
    private val inline = InlineCommandQueue(host, listing::stepTransfer)
    private val ops = MediaOps(host)

    override fun fetchFileList(ip: String): List<CameraFile> = listing.fetchNewest(ip)

    override val listingGap get() = state.gap

    private var keepAliveThread: Thread? = null

    /** A bound UDP socket cannot migrate between Android networks. Keep the listing and its cursor. */
    @Synchronized
    internal fun restoreLink(current: () -> Boolean): Boolean {
        if (!current()) return false
        val ip = tx.peerIp ?: return false
        keepAliveOn = false
        val previous = keepAliveThread
        previous?.join(2000)
        if (previous?.isAlive == true || !current()) return false
        tx.close()
        val ready = try {
            openAndRegister(ip) && current()
        } catch (e: IOException) {
            log("datalink: rejoin failed (${e.javaClass.simpleName})")
            false
        }
        if (!ready) tx.close()
        return ready
    }

    /** The newest page again, on the session that is still open. Null when only a new session can bring it. */
    @Synchronized
    internal fun relist(): List<CameraFile>? {
        repeatStatus()
        return listing.relist()
    }

    @Synchronized
    override fun fetchNextPage(): List<CameraFile> = listing.fetchNextPage()

    @Synchronized
    override fun expandBurstGroup(lead: CameraFile): List<CameraFile> = listing.expandBurstGroup(lead)

    @Synchronized
    override fun getHighlights(handle: Long): List<Int> = ops.getHighlights(handle)

    @Synchronized
    override fun deleteFiles(handles: List<Long>): Int? = ops.deleteFiles(handles)

    @Synchronized
    override fun setFavorite(handle: Long, on: Boolean): Boolean = ops.setFavorite(handle, on)

    /**
     * Run a command INLINE on the live keep-alive session and return its reply payload (bytes after the
     * DUML header, before the CRC), or null on timeout. Blocking; call off the UI thread. Returns null
     * immediately if the keep-alive isn't running, so callers can fall back to a fresh session.
     */
    fun runCommand(
        set: Int, cmd: Int, payload: ByteArray, receiverType: Int, receiverId: Int,
        cmdType: Int = 2, replySet: Int = set, replyCmd: Int = cmd, timeoutMs: Long = 2500,
    ): ByteArray? =
        inline.runCommand(set, cmd, payload, receiverType, receiverId, cmdType, replySet, replyCmd, timeoutMs)

    /**
     * Run a manifest-stream query (group-expand / pagination) INLINE on the live session: send [payload],
     * then [primeFrames] one tick later, collect the `0x00/0x27` stream until the file count settles, and return
     * the raw blob (feed to `manifestBytes` + `decodeManifest`). Null if the keep-alive isn't running.
     */
    fun runManifestQuery(
        payload: ByteArray, vararg primeFrames: ByteArray, timeoutMs: Long = 4000, sdList: Boolean = false,
    ): ByteArray? {
        if (!keepAliveOn) return null
        return inline.runManifestQuery(payload, *primeFrames, timeoutMs = timeoutMs,
            sdTransfer = if (sdList) ListTransfer.byTick(ListWire.SD_QUERY_CTR, state.holds(Pagination.SD_STORE)) else null,
            internalTransfer = if (sdList) ListTransfer.byTick(ListWire.INTERNAL_QUERY_CTR, state.holds(Pagination.INTERNAL_STORE)) else null)
    }

    /**
     * Bring the datalink up ([openDatalink]) and then register: device-info, register, gimbal-init and
     * the param subscriptions. Leaves the socket open and the send sequence synced on success.
     *
     * Shared by [fetchFileList] and the delete flow — the delete re-runs this so it rides the same
     * fresh, in-window session the list does.
     */
    private fun openAndRegister(ip: String, subscribe: Boolean = true): Boolean {
        if (!openDatalink(ip)) return false

        // Registration.
        sendDuml(0x00, 0x81, SessionFrames.appDeviceInfo(), receiverType = 0x08, receiverId = 2, cmdType = 4)
        recvAll(400); sendAck()
        sendDuml(0x00, 0x88, SessionFrames.APP_PRESENCE, receiverType = 0x08, receiverId = 1)
        recvAll(400); sendAck()
        sendDuml(0x03, 0xDA, hex("05ffffffff"), receiverType = 0x03, receiverId = 0)
        recvAll(400); sendAck()
        // Status subscriptions only feed the live pill; the delete session skips them to save ~4 s.
        if (subscribe) {
            // Back to back, like Mimo (all 80 of its frames inside 258 ms), then drain once. Waiting
            // ~300 ms per key served no purpose — the camera doesn't gate the next subscription on the
            // previous reply — and with 54 keys that pause would have cost 16 s of connect time.
            var subId = 0x69DF
            for ((i, p) in SessionFrames.paramSubs.withIndex()) {
                sendDuml(0x00, 0x99, SessionFrames.subscription(p, subId), receiverType = 0x08, receiverId = 1)
                subId++
                if (i % 8 == 7) { recvAll(20); sendAck() }   // let the socket breathe, keep the ACKs flowing
                onFetchProgress?.invoke(22 + (i * 20) / SessionFrames.paramSubs.size)
            }
            repeat(4) { recvAll(400); sendAck() }
        }
        return true
    }

    /**
     * How long a registered session keeps accepting inline command WRITES.
     *
     * Two cameras, and they do NOT agree — the Xtra's window is the shorter of the two:
     *
     *     Nano       ok at 45 s, 57 s, 66 s   ·  no reply at 74 s, 94 s, 124 s, 142 s
     *     Edge Pro   no reply at 51.6 s
     *
     * Reads are unaffected on both — a pagination query at 82 s in the Nano session returned normally.
     * 40 s sits under the Xtra's only observed failure with room to spare; 55 s did not, and a favourite
     * at 51.6 s slipped through and missed. Erring low is cheap: the refresh costs one handshake and only
     * happens when a write is actually requested on an old session, whereas erring high costs the full
     * dead-wait-plus-verify path the mitigation exists to avoid.
     *
     * This is a MITIGATION, not the fix. Something in the sliding-window sequence handling
     * (`DumlTransport.routingHeader` / advance) drifts out of the camera's write-accept range and we do
     * not yet know what — the header comment there claims the window isn't enforced, which our own
     * measurement contradicts, so a pcap of one of our long sessions against Mimo's needs to settle it.
     * Until then, re-registering on a schedule we choose beats discovering it by timing out: the old
     * path burned 10 s waiting for a reply that was never coming, then re-registered anyway and re-listed
     * the whole manifest to verify — ~28 s in total.
     */
    private val WRITE_WINDOW_MS = 40_000L

    /**
     * Re-register before a write when the session is too old to accept one.
     *
     * Costs a handshake but lands the write inline afterwards, skipping both the doomed attempt and the
     * verify re-list. Briefly drops playback — closing the socket is what takes the camera out of it —
     * which is the same dip the old fallback caused, just sooner and without the wasted wait.
     */
    // NOTE on @Synchronized, here and on fetchNextPage / expandBurstGroup / deleteFiles / setFavorite:
    // every one of these can tear the keep-alive down, close the socket and re-register. Two of them at
    // once is two threads calling openAndRegister on the same transport, and the result is exactly the
    // wreckage this session's fixes were meant to end. Observed on an Xtra Edge Pro while scrolling and
    // favouriting at the same time: a write-refresh registered at 09:49:13, pagination's own fallback
    // opened a second handshake 4 s later, playback then failed all 3 confirm attempts because the socket
    // went out from under it, the favourite got no reply, and the manifest came back as 41 KB of garbage
    // with no CompositePack records. Serialising a favourite against a delete was not enough — pagination
    // runs off the scroll handler and never touched cmdExec. The lock is the CameraSession instance and
    // Java monitors are reentrant, so deleteFiles -> refreshSessionForWrite nests without deadlocking.
    @Synchronized
    private fun refreshSessionForWrite(what: String): Boolean {
        // DEBUG (`--ez nowriterefresh true`): let the write go out on however old a session it finds.
        // The mitigation below hides the very thing it mitigates — with it on, no write ever reaches the
        // camera on a session old enough to have drifted, so whether the drift is still there cannot be
        // observed. Turning it off is how a control-window change gets tested rather than assumed.
        if (debugNoWriteRefresh) {
            if (keepAliveOn && sessionAgeMs() > WRITE_WINDOW_MS)
                log("datalink: nowriterefresh — attempting $what on a ${sessionAgeMs() / 1000}s session")
            return false
        }
        if (!keepAliveOn || sessionAgeMs() <= WRITE_WINDOW_MS) return false
        val ip = tx.peerIp ?: return false
        log("datalink: session is ${sessionAgeMs() / 1000}s old — re-registering before $what " +
            "(writes stop being answered past ~${WRITE_WINDOW_MS / 1000}s)")
        keepAliveOn = false
        runCatching { Thread.sleep(600) }        // let the keep-alive loop finish its recv and exit
        tx.close()
        if (!openAndRegister(ip, subscribe = false)) {
            log("datalink: re-register before $what FAILED — attempting the write anyway")
            return false
        }
        startKeepAlive()
        return true
    }

    /**
     * Keep the datalink alive (ACK ~2×/s so the AP doesn't sleep), beat `0x00/0x88` at ~1 Hz to hold
     * **playback mode** for the whole browse session (so inline commands needing it —
     * favorite/group-expand/pagination — work), decode the status frames (battery/storage/firmware)
     * the camera pushes on its own, and service the inline command queue ([runCommand]).
     *
     * It polls the camera for **nothing**. Status arrives unprompted once registered, and the three
     * frames this loop used to send — `0x02/0x8E`, `0x02/0xA0`, `0x02/0x61` — are respectively a
     * parameter GET that knocks the camera out of playback, Audio Param Get, and Histogram Get.
     */
    override fun startKeepAlive() {
        if (keepAliveOn) return
        keepAliveOn = true
        playback.released = false
        resetStatus()
        Thread {
            var tick = 0
            // Unconditional, and cheap when it is a no-op: [playback.enterConfirmed] asks the camera
            // first and returns straight away if it is already in playback. Gating this on our own
            // playback.held instead was wrong — that flag survives a re-registration, so a refreshed
            // session (the delete flow) would have skipped entry on a body that drops the mode when
            // the old session goes away, and written outside playback believing it held.
            playback.enterConfirmed()
            while (keepAliveOn) {
                runCatching {
                    val dg = recvAll(200)
                    parseStatus(dg)
                    inline.service(dg)
                    sendAck()
                    // NO 0x02/0x8E here. It was sent ~3x/s as a "heartbeat" with payload 00011400, and
                    // it is what kept dragging the camera back out of playback about a second after we
                    // put it in — which is why a Pocket 3 stayed in capture through a transfer, and why
                    // delete only ever answered inline when it happened to be issued within a few
                    // seconds of connecting. Later deletes hit a camera no longer in playback, got no
                    // reply, and paid ~28 s for the verify re-list instead.
                    //
                    // Mimo does not send it WHILE HOLDING PLAYBACK, which is the case that matters
                    // here. In a 49 s Nano session (reference/captures/wifi/mimo_nano_delete.pcap) it
                    // enters playback once and sends 0x02/0x8E, 0x02/0xa0 and 0x02/0x61 exactly ZERO
                    // times, yet still gets status — because the camera PUSHES 0x02/0x80 (493x) and
                    // 0x02/0x82 (480x) on its own once registered. The polls were never needed for the
                    // pill; parseStatus reads those pushes either way.
                    //
                    // Not a blanket rule about the command: doing the same delete on an Xtra
                    // (mimo_xtra_delete.pcap) Mimo sends 486 of them and never enters playback at all.
                    // Two different strategies, per model.
                    //
                    // ~1 Hz app-presence beat (tick is 300 ms). Without it the camera drops playback a
                    // second after we set it — see SessionFrames.APP_PRESENCE. This is the beat 0x02/0x8E was standing
                    // in for, badly: we polled it *during* playback, which is what knocked the mode out.
                    if (tick % 3 == 0)
                        sendDuml(0x00, 0x88, SessionFrames.APP_PRESENCE, receiverType = 0x08, receiverId = 1)
                    // No 0x02/0xA0 or 0x02/0x61 either. Both were polled here as "state query" and
                    // "status poll", which is not what they are: DJI's own command catalogue names them
                    // **Audio Param Get** and **Histogram Get**. Neither feeds the pill — the camera
                    // pushes 0x02/0x80 and 0x02/0x82 unprompted once registered — so for us they were
                    // two writes a second buying nothing, on a link whose write budget is the very
                    // thing that runs out.
                    //
                    // This said "Mimo sends neither", which was read off one Nano capture and is not
                    // true generally: on a Pocket 3 the official app sends 1044 of 0x02/0xA0 and 210
                    // of 0x02/0x61 in two minutes. It polls them because it draws an audio meter and a
                    // histogram; we draw neither. Not sending them is still right for this app — the
                    // claim about the other app was not.
                    // Re-assert playback every ~10 s. Belt and braces: with 0x02/0x8E gone the mode
                    // should simply stay, but the camera can also be knocked out of it by something we
                    // don't control — a button press on the body, a mode change, a firmware quirk — and
                    // silently losing it costs a 28 s delete. Idempotent and one frame per 33 ticks.
                    // Recording has taken the camera out of playback. Neither re-enter nor leave it then.
                    if (recording) playback.held = false
                    if (playback.held && tick % 33 == 0)
                        playback.reassert()
                    inline.dispatchNext()
                    if (keepAliveOn && playback.held && clock.due(SystemClock.elapsedRealtime())) {
                        sendTime()
                    }
                }
                runCatching { Thread.sleep(300) }
                tick++
            }
            // The loop also stops for a fresh-session fallback, which resumes browsing straight after —
            // only a real teardown releases the mode, the same way Mimo leaves the album rather than
            // toggling per operation.
            if (playback.releaseOnExit && playback.held) playback.leave()
            playback.released = true
        }.apply {
            isDaemon = true
            name = "datalink-keepalive"
            keepAliveThread = this
        }.start()
    }

    /**
     * Hand the camera back before dropping the link, so it isn't left parked in playback.
     *
     * The leave has to be sent BY the keep-alive thread (unsynchronized sequence counters — see
     * [playback.enterConfirmed]), so this asks it to and waits briefly for it to finish. Bounded tight:
     * a caller that closes and immediately re-opens must not be stalled, and a missed leave costs
     * nothing worse than a camera sitting in playback until it sleeps.
     */
    override fun close() {
        if (playback.held && keepAliveOn) {
            playback.releaseOnExit = true
            keepAliveOn = false
            val deadline = System.currentTimeMillis() + 500
            while (!playback.released && System.currentTimeMillis() < deadline) runCatching { Thread.sleep(25) }
            playback.releaseOnExit = false
        }
        super.close()
    }

    /** Scan datagrams for DUML status frames (SOF 0x55; cmd set/id at header offsets 9/10) and decode. */
    private fun parseStatus(datagrams: List<ByteArray>) {
        StatusFrames.forEachFrame(datagrams) { set, id, p ->
            if (set == 0x00 && id == 0x6a) p.firstOrNull()?.let { onClock?.invoke(it.toInt() == 0) }
            else applyStatusFrame(set, id, p)
        }
        emitStatusIfChanged()
    }

    /**
     * Set the camera clock + timezone to the phone's (DUML **0x00/0x6a**, from a Mimo capture):
     * `01 00` · **unix seconds** (u64-LE) · **UTC offset minutes** (u16-LE, signed) · `len:u8` ·
     * IANA tz id ASCII (e.g. `Europe/Madrid`). Only drain replies during initial setup; the
     * keep-alive loop must dispatch all incoming frames to its existing command queue.
     */
    private fun syncTime() {
        sendTime()
        val replies = recvAll(300)
        sendAck()
        // SetTime has a one-byte result; a successful reply may start with 00 01.
        val status = findReply(replies, 0x00, 0x6a)?.firstOrNull()?.toInt()?.and(0xff)
        log("datalink: clock response=${status ?: "unknown"}")
        onClock?.invoke(status == 0)
    }

    private val clock = CameraClock()

    private fun sendTime() {
        clock.requested(SystemClock.elapsedRealtime())
        val nowMs = System.currentTimeMillis()
        val tz = TimeZone.getDefault()
        val nowSec = nowMs / 1000L
        val offMin = tz.getOffset(nowMs) / 60000                  // signed minutes east of UTC
        // Receiver 0x28 = (id 1 << 5) | type 0x08 — the system/RTC subsystem (same one 0x00/0x99
        // subscribes to). Mimo addresses SetTime here; the file/media receiver (0x01) silently drops it.
        sendDuml(0x00, 0x6a, SessionFrames.setTimePayload(nowMs, tz), receiverType = 0x08, receiverId = 1)
        log("datalink: clock requested UTC offset=${offMin}min unix=$nowSec")
    }

    companion object {
        internal fun pageSizeNow() = debugPageSize.takeIf { it in 1..255 } ?: Pagination.PAGE_SIZE

        /**
         * `--ez nowriterefresh true` — DEBUG ONLY, off in every ordinary run.
         *
         * Suppresses [refreshSessionForWrite] so an inline command goes out on whatever session exists,
         * however old. The point is to make the write cliff observable again: the refresh is a
         * mitigation that fires before any write can reach a drifted session, so with it in place a
         * session-sequence change cannot be told from no change at all.
         */
        @Volatile
        var debugNoWriteRefresh = false

        /**
         * `--ez pageforce true` — DEBUG ONLY. Keep paging while a cursor still advances and the page
         * brought new files, ignoring the short-page end-of-list test. Walks past a page the count rule
         * would have called final, so the log shows whether anything was behind it.
         */
        @Volatile
        var debugPageForce = false

        /**
         * `--ei pagesize N` — DEBUG ONLY (1..255). Records asked for per list query instead of Mimo's
         * 45. A camera that honours a bigger page gives an independent listing to compare a walk against.
         */
        @Volatile
        var debugPageSize = 0
    }
}
