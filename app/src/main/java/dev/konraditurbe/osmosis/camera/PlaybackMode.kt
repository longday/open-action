package dev.konraditurbe.osmosis.camera

import dev.konraditurbe.osmosis.net.DumlTransport.Companion.hex

internal class PlaybackMode(private val link: WireLink) {
    // ---- playback mode -------------------------------------------------------------------------
    // Playback (0x02/0x0c = 01 01 00 01) is a CAMERA-WIDE mode, not a per-command flag, and it is what
    // takes the camera out of capture: on a Pocket 3 the gimbal parks, which is what a user offloading
    // a session actually wants. Mimo treats it as owned for the whole browse — from a Nano capture:
    //
    //     1.10s APP->CAM 01010001      enter
    //     1.33s CAM->APP 00            confirmed
    //     … 48 s of browsing, thumbnails and a DELETE, no further 0x02/0x0c at all …
    //
    // and in a longer one it held for 128 s straight, left only when the user backed out of the album,
    // and on re-entry sent the enter TWICE 0.6 s apart — i.e. Mimo retries until the camera answers.
    //
    // We used to fire the enter once and never look at the reply, then send LEAVE at the end of every
    // fresh-session fallback (favorite, highlights). So the mode flapped on/off underneath operations
    // that assume it is held, which is what made favourites and deletes race and let a Pocket 3 sit in
    // capture mode — recording — throughout a transfer. Now: confirm on entry, retry, hold for the
    // whole session, and release only on teardown.
    @Volatile var held = false
    /** Set by [CameraSession.close] so the keep-alive thread sends the leave before the socket goes. */
    @Volatile var releaseOnExit = false
    @Volatile var released = false

    /**
     * Put the camera into playback and wait for it to say so, retrying like Mimo does.
     *
     * The old code sent this once and never read the reply, so a camera that was busy, still waking, or
     * mid-mode-change simply stayed in capture and nothing noticed. The camera answers `0x02/0x0c` with
     * a status byte; Mimo waits for that and re-sends if it doesn't come (observed: two sends 0.6 s
     * apart on re-entering the album).
     *
     * Runs ON the keep-alive thread, before its loop. That matters: [link.sendDuml] bumps `cmdCounter` and
     * `dumlSeq` with no lock, so sending playback frames from any other thread would interleave the
     * sequence numbers and get subsequent commands rejected as out-of-window.
     */
    fun enterConfirmed(attempts: Int = 3): Boolean {
        // Ask the camera before telling it anything. Playback is camera-wide and outlives our session,
        // so after a re-registration it is usually still in it — and on a body that refuses 0x02/0x0c
        // this saves three pointless refusals. Costs one drain when the mode really is off.
        link.ingestStatus(link.recvAll(120))
        if (link.playbackReported == true) {
            held = true
            link.log("datalink: playback mode already held (camera says so)")
            return true
        }
        repeat(attempts) { n ->
            link.sendDuml(0x02, 0x0C, SessionFrames.PLAYBACK_ENTER, receiverType = 0x01, receiverId = 0)
            val deadline = System.nanoTime() + 900_000_000L
            while (System.nanoTime() < deadline) {
                val dg = link.recvAll(100)
                link.ingestStatus(dg)                       // also updates link.playbackReported, which decides this
                // The CAMERA's answer decides it, not the command's. A Pocket 3 replies status 0 to
                // this and stays in capture — screen on the live view, gimbal unfolded — so an ack
                // means "received", nothing more. Bit 30 is the only thing that means "in playback".
                if (link.playbackReported == true) {
                    held = true
                    link.log("datalink: playback mode held" + if (n > 0) " (confirmed on attempt ${n + 1})" else "")
                    return true
                }
                val reply = link.findReply(dg, 0x02, 0x0C)
                if (reply != null) {
                    val status = reply[0].toInt() and 0xFF
                    if (status != 0x00) {
                        // A refusal is definitive. Re-sending a command the body does not implement
                        // costs a second an attempt and cannot start working, so switch route now.
                        link.log("datalink: playback refused (0x%02x) — trying 0x01/0x01".format(status))
                        return enterViaControl()
                    }
                }
                link.sendAck()
            }
        }
        // 0x02/0x0c did not move the camera. Try the other route before giving up.
        if (enterViaControl()) return true
        // Not fatal — the browse still works, but the camera stays in capture (gimbal unfolded, and it
        // can still be recording), so say so rather than pretend we hold it.
        link.log("datalink: playback mode NOT confirmed after $attempts attempts — camera may still be in capture")
        return false
    }

    /**
     * The Pocket 3's playback entry: `0x01/0x01` (`SPECIAL Control`), not `0x02/0x0c`.
     *
     * Replayed from a labelled capture of the official app on a Pocket 3 (2026-08-17), where
     * `0x02/0x0c` does not appear once in 128 s. Two payloads go out at ~20 Hz across 1.35 s and the
     * camera's playback bit sets 358 ms into the second; nothing else in that capture uses cmdset
     * `0x01`. `cmd_type 0x00` and no reply, so there is nothing to wait for — [link.playbackReported] is
     * the only signal, which is exactly why this is safe to attempt on any body: a camera that ignores
     * it leaves the bit alone and we report not-held, the same as before.
     *
     * The two payloads differ in byte 0 (`03`→`00`) and byte 9 (`07`→`04`). Which one carries the mode
     * is unknown, so both are sent verbatim in the captured order rather than reduced to a guess.
     *
     * No exit counterpart: the capture never left playback, so there is nothing to replay for it.
     * Teardown still sends `0x02/0x0c 01010000`, which a Pocket 3 ignores as harmlessly as the enter.
     */
    private fun enterViaControl(): Boolean {
        link.log("datalink: 0x02/0x0C did not move the camera — trying 0x01/0x01 (the Pocket 3 route)")
        val prelude = hex("0300000000040000000701")
        val enter = hex("0000000000040000000401")
        val deadline = System.nanoTime() + 2_500_000_000L
        var sent = 0
        var silent = 0
        while (System.nanoTime() < deadline) {
            // Six of the first, then the second for the rest — the capture's own proportions.
            link.sendDuml(0x01, 0x01, if (sent < 6) prelude else enter,
                receiverType = 0x01, receiverId = 0, cmdType = 0)
            sent++
            val got = link.recvAll(50)
            link.ingestStatus(got)
            if (link.playbackReported == true) {
                held = true
                link.log("datalink: playback mode held via 0x01/0x01 (after $sent frames)")
                return true
            }
            // Stop if the camera has gone quiet. This is cmd_type 0 with no reply, so the state bit is
            // the only feedback and there is nothing else to notice a departure by — without this the
            // burst keeps firing into a camera that is powering down (its 5-minute idle timer lands
            // mid-session readily enough), which is the last thing to be writing an unknown control
            // command into.
            silent = if (got.isEmpty()) silent + 1 else 0
            if (silent >= 8) {
                link.log("datalink: 0x01/0x01 — camera stopped answering after $sent frames, aborting")
                return false
            }
        }
        link.log("datalink: 0x01/0x01 sent $sent frames, camera still reports capture")
        return false
    }

    fun reassert() {
        link.sendDuml(0x02, 0x0C, SessionFrames.PLAYBACK_ENTER, receiverType = 0x01, receiverId = 0)
    }

    fun leave() {
        runCatching {
            link.sendDuml(0x02, 0x0C, SessionFrames.PLAYBACK_LEAVE, receiverType = 0x01, receiverId = 0)
            link.recvAll(150)
        }
        held = false
        link.log("datalink: playback mode released")
    }
}
