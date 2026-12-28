package io.longday.openaction.nas

import java.security.SecureRandom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NasProfileTest {
    // Official TestObscure vector from rclone v1.76.1, fs/config/obscure/obscure_test.go.
    @Test fun actionProfileMatchesRcloneWithoutPaddingOrTrailingNewline() {
        val random = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) = bytes.fill(97)
        }
        val destination = NasDestination("192.0.2.1", "test", "potato")
        assertEquals(
            "[smb]\ntype = smb\nhost = 192.0.2.1\ndisk = ActionDrop\nuser = test\n" +
                "pass = YWFhYWFhYWFhYWFhYWFhYXMaGgIlEQ",
            String(destination.profile(random)),
        )
    }

    @Test fun extraConfigLinesCannotChangeTheDestination() {
        assertThrows(IllegalArgumentException::class.java) {
            NasDestination("192.0.2.1", "user\nhost = 192.0.2.2", "potato").profile()
        }
    }
}
