package io.github.gprot42.trupost.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.util.Base64

class PgpBackupTest {
    @Test
    fun `a backup needs its passphrase and brings back the same key`() {
        val backup = Pgp.exportSecret(key.secretArmored, "correct horse".toCharArray())
        assertTrue(backup.startsWith("-----BEGIN PGP PRIVATE KEY BLOCK-----"))
        assertNotEquals(key.secretArmored, backup)
        assertThrows(PgpException.WrongPassphrase::class.java) { Pgp.importSecret(backup, "wrong".toCharArray()) }
        assertThrows(PgpException.WrongPassphrase::class.java) { Pgp.importSecret(backup, null) }

        val restored = Pgp.importSecret(backup, "correct horse".toCharArray())
        assertEquals(key.info.fingerprint, restored.info.fingerprint)
        // The restored key still opens what was encrypted to the original.
        val sealed = Pgp.encrypt("hello".toByteArray(), listOf(key.publicArmored))
        assertArrayEquals("hello".toByteArray(), Pgp.decrypt(sealed, listOf(restored.secretArmored)).plain)
    }

    @Test
    fun `a locked backup cannot decrypt until it is imported`() {
        val backup = Pgp.exportSecret(key.secretArmored, "pw".toCharArray())
        val sealed = Pgp.encrypt("hello".toByteArray(), listOf(key.publicArmored))
        assertThrows(PgpException::class.java) { Pgp.decrypt(sealed, listOf(backup)) }
    }

    @Test
    fun `autocrypt key data is the public key in base64 and reads back`() {
        val data = Pgp.autocryptKeydata(key.publicArmored)
        assertTrue(data.none { it.isWhitespace() || it == '-' })
        val back = Pgp.readPublicKeys(Base64.getDecoder().decode(data)).single()
        assertEquals(key.info.fingerprint, back.info.fingerprint)
        assertTrue(back.info.canEncrypt)
    }

    companion object {
        private lateinit var key: PgpGeneratedKey

        @JvmStatic
        @BeforeClass
        fun makeKey() {
            key = Pgp.generate("Backup Test", "backup@example.org")
        }
    }
}
