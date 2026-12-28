package io.longday.openaction.nas

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// rclone v1.76.1 fs/config/obscure: a public format constant, not a secret.
// This is reversible obfuscation. Never persist or log the generated profile.
private val formatKey = SecretKeySpec(
    Base64.getDecoder().decode("nJNbSHMKVU1r/XxjyIapK9OQGY64Eor79N4WK4uV9jg="), "AES",
)

/** The receiver owns both the LAN address and the generated, single-session account. */
internal fun NasDestination.profile(random: SecureRandom = SecureRandom()): ByteArray {
    require(address.none { it == '\r' || it == '\n' } && user.none { it == '\r' || it == '\n' })
    val header = "[smb]\ntype = smb\nhost = $address\ndisk = $share\nuser = $user\npass = ".toByteArray()
    val clear = password.toByteArray()
    val data = ByteArray(16 + clear.size)
    try {
        val iv = ByteArray(16).also(random::nextBytes)
        iv.copyInto(data)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, formatKey, IvParameterSpec(iv))
        cipher.doFinal(clear, 0, clear.size, data, iv.size)
        val encoded = Base64.getUrlEncoder().withoutPadding().encode(data)
        return try {
            header + encoded
        } finally {
            encoded.fill(0)
        }
    } finally {
        clear.fill(0)
        data.fill(0)
        header.fill(0)
    }
}
