package io.github.gprot42.trupost.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PgpPassphraseTest {
    private val plain = """{"format":"trupost-backup","settings":{"theme":"DARK"}}""".toByteArray()

    @Test
    fun `round trip with the right passphrase`() {
        val armored = PgpPassphrase.encrypt(plain, "correct horse battery".toCharArray())
        assertTrue(armored.startsWith("-----BEGIN PGP MESSAGE-----"))
        assertArrayEquals(plain, PgpPassphrase.decrypt(armored.toByteArray(), "correct horse battery".toCharArray()))
    }

    @Test
    fun `a wrong passphrase is reported as such`() {
        val armored = PgpPassphrase.encrypt(plain, "right".toCharArray())
        assertThrows(PgpException.WrongPassphrase::class.java) { PgpPassphrase.decrypt(armored.toByteArray(), "wrong".toCharArray()) }
    }

    @Test
    fun `text that isn't such a message is refused`() {
        assertThrows(PgpException.Malformed::class.java) { PgpPassphrase.decrypt("hello".toByteArray(), "x".toCharArray()) }
    }
}
