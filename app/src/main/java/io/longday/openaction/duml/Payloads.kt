package io.longday.openaction.duml

import java.util.UUID

// Vendored/adapted from https://github.com/dimadesu/dji-remote (com.dimadesu.djiremote.dji.DjiPayloads).
// MIT License.

/** DJI string field: [len:u8][utf8 bytes]. */
fun djiPackString(value: String): ByteArray {
    val data = value.toByteArray(Charsets.UTF_8)
    val writer = ByteWriter()
    writer.writeUInt8(data.size)
    writer.writeBytes(data)
    return writer.data
}

/**
 * SetPairingPIN (CmdSet 0x07 / CmdId 0x45) payload.
 *
 * The first field is a stable app identifier (here the 32-hex UUID moblin/dji-remote uses),
 * followed by the PIN packstring. For the Osmo 360 family the identifier can also be a
 * 15-digit string; we keep this known-accepted blob for the initial handshake attempt and
 * will make the identifier configurable once we see how the Nano responds.
 */
class DjiPairMessagePayload(
    private val pairPinCode: String,
    /**
     * The app identity presented alongside the PIN, and **the string a device keys its remembered
     * approval on** — proven on a Mavic 3 by sending a rotated one: an identity the aircraft had
     * never seen turned a silent re-pair (`0x45` → `0x01`) into a full approval round
     * (`0x45` → `0x02`, LEDs chasing, power-button hold, `0x07/0x46`). Present a known identity and
     * the aircraft skips straight past all of it.
     *
     * Both values are 32 characters, so the frame length is unchanged either way.
     */
    private val identifier: String = DEFAULT_IDENTIFIER,
) {
    companion object {
        /** What moblin/dji-remote use; accepted by every Osmo camera. */
        const val DEFAULT_IDENTIFIER = "284ae5b8d76b3375a04a6417ad71bea3"

        /**
         * A fresh per-install identity in the shape DJI Fly uses with a Mavic 3: a UUID with the last
         * group cut to 8 hex, 32 characters in all. An identity that an aircraft has not approved asks
         * for approval, so a borrowed one gains nothing.
         *
         * Must be generated **once and persisted** — a new identity per launch would ask the user to
         * hold the power button on every single connect, and would burn a remembered-pairing slot each
         * time.
         */
        fun newInstallIdentity(): String = UUID.randomUUID().toString().take(32)
    }

    fun encode(): ByteArray {
        val writer = ByteWriter()
        writer.writeBytes(djiPackString(identifier))
        writer.writeBytes(djiPackString(pairPinCode))
        return writer.data
    }
}
