package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPEncryptedDataList
import org.bouncycastle.openpgp.PGPObjectFactory
import org.bouncycastle.openpgp.PGPPublicKeyEncryptedData
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PgpPostQuantumTest {
    private val plain = "Stored today, still secret in thirty years.".toByteArray()

    /** The public-key algorithms a message's session key was encrypted with: one per recipient key. */
    private fun algorithmsOf(message: ByteArray): List<Int> {
        val factory = PGPObjectFactory(PGPUtil.getDecoderStream(message.inputStream()), BcKeyFingerprintCalculator())
        val list = generateSequence { factory.nextObject() }.filterIsInstance<PGPEncryptedDataList>().first()
        return list.encryptedDataObjects.asSequence().filterIsInstance<PGPPublicKeyEncryptedData>().map { it.algorithm }.toList()
    }

    @Test
    fun `adding post-quantum protection keeps the key's identity and adds one subkey`() {
        val before = Pgp.generate("Ada", "ada@example.org")
        assertFalse(before.info.postQuantum)
        val after = Pgp.addPostQuantum(before.secretArmored)
        assertTrue(after.info.postQuantum)
        assertEquals(before.info.fingerprint, after.info.fingerprint)
        assertEquals(before.info.userIds, after.info.userIds)
        // The public key someone else reads says so too, and adding again changes nothing.
        assertTrue(Pgp.readPublicKeys(after.publicArmored.toByteArray()).single().info.postQuantum)
        assertEquals(after.publicArmored, Pgp.addPostQuantum(after.secretArmored).publicArmored)
    }

    @Test
    fun `mail to a post-quantum key uses only the post-quantum subkey, and opens`() {
        val key = Pgp.addPostQuantum(Pgp.generate("Ada", "ada@example.org").secretArmored)
        val message = Pgp.encrypt(plain, listOf(key.publicArmored), signWithSecretArmored = key.secretArmored)
        assertEquals(listOf(PublicKeyAlgorithmTags.MLKEM768_X25519), algorithmsOf(message))
        val opened = Pgp.decrypt(message, listOf(key.secretArmored), listOf(key.publicArmored))
        assertArrayEquals(plain, opened.plain)
    }

    @Test
    fun `mail to one post-quantum and one ordinary recipient reaches both`() {
        val modern = Pgp.addPostQuantum(Pgp.generate("Ada", "ada@example.org").secretArmored)
        val classic = Pgp.generate("Bob", "bob@example.org")
        val message = Pgp.encrypt(plain, listOf(modern.publicArmored, classic.publicArmored))
        assertEquals(setOf(PublicKeyAlgorithmTags.MLKEM768_X25519, PublicKeyAlgorithmTags.RSA_GENERAL), algorithmsOf(message).toSet())
        assertArrayEquals(plain, Pgp.decrypt(message, listOf(modern.secretArmored)).plain)
        assertArrayEquals(plain, Pgp.decrypt(message, listOf(classic.secretArmored)).plain)
    }

    @Test
    fun `mail encrypted before the upgrade still opens after it`() {
        val before = Pgp.generate("Ada", "ada@example.org")
        val old = Pgp.encrypt(plain, listOf(before.publicArmored))
        val after = Pgp.addPostQuantum(before.secretArmored)
        assertArrayEquals(plain, Pgp.decrypt(old, listOf(after.secretArmored)).plain)
    }

    @Test
    fun `a backup with a passphrase keeps the post-quantum subkey`() {
        val key = Pgp.addPostQuantum(Pgp.generate("Ada", "ada@example.org").secretArmored)
        val message = Pgp.encrypt(plain, listOf(key.publicArmored))
        val backup = Pgp.exportSecret(key.secretArmored, "correct horse".toCharArray())
        val restored = Pgp.importSecret(backup, "correct horse".toCharArray())
        assertTrue(restored.info.postQuantum)
        assertArrayEquals(plain, Pgp.decrypt(message, listOf(restored.secretArmored)).plain)
    }

    @Test
    fun `the Autocrypt form of the key carries the post-quantum subkey`() {
        val key = Pgp.addPostQuantum(Pgp.generate("Ada", "ada@example.org").secretArmored)
        val carried = java.util.Base64.getDecoder().decode(Pgp.autocryptKeydata(key.publicArmored))
        assertTrue(Pgp.readPublicKeys(carried).single().info.postQuantum)
    }
}
