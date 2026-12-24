package io.longday.openaction.rsdk

import io.longday.openaction.camera.SessionFrames
import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.duml.OsmoCommands
import java.util.TimeZone

/** Action 6 accepts DUML SetTime only before the R-SDK handshake. All events run on the main looper. */
internal class RemoteClock(
    private val later: (Long, () -> Unit) -> Unit,
    private val write: (ByteArray) -> Boolean,
    private val ready: (Int?) -> Unit,
) {
    private enum class Phase { WAKE, PAIR, PAIRED, SET, DONE }
    private var phase = Phase.WAKE

    fun start() {
        later(1200) { finish(null) }
        if (!write(OsmoCommands.sessionPing(OsmoCommands.SESSION_WAKE))) return finish(null)
        // fff5 uses write-without-response; the camera drops back-to-back requests.
        later(140) {
            if (phase != Phase.WAKE) return@later
            phase = Phase.PAIR
            if (!write(OsmoCommands.setPairingPin("osmo"))) finish(null)
        }
    }

    fun receive(frame: DjiMessage) {
        if (frame.flags != 0xc0) return
        when {
            phase == Phase.PAIR && frame.type ushr 8 == 0x4507 && frame.id == OsmoCommands.PAIR_MSG_ID -> {
                val p = frame.payload
                if (p.size < 2 || p[0].toInt() != 0 || p[1].toInt() != 1) return finish(null)
                // The pairing response can arrive before the camera accepts the next command.
                phase = Phase.PAIRED
                later(150) {
                    if (phase != Phase.PAIRED) return@later
                    phase = Phase.SET
                    val body = SessionFrames.setTimePayload(System.currentTimeMillis(), TimeZone.getDefault())
                    if (!write(DjiMessage(0x2802, TIME_ID, 0x6a0040, body).encode())) finish(null)
                }
            }
            phase == Phase.SET && frame.type ushr 8 == 0x6a00 && frame.id == TIME_ID ->
                finish(frame.payload.firstOrNull()?.toInt()?.and(0xff))
        }
    }

    fun cancel() { phase = Phase.DONE }

    private fun finish(result: Int?) {
        if (phase == Phase.DONE) return
        cancel()
        ready(result)
    }

    private companion object { const val TIME_ID = 0x806a }
}
