package io.github.gprot42.trupost.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.security.SecureRandom

class PgpTest {
    companion object {
        private lateinit var alice: PgpGeneratedKey
        private lateinit var bob: PgpGeneratedKey
        private lateinit var carol: PgpGeneratedKey
        private var before = 0L

        /** RSA 3072 takes seconds per key, so the three are made once. */
        @JvmStatic
        @BeforeClass
        fun makeKeys() {
            before = System.currentTimeMillis()
            alice = Pgp.generate("Alice Example", "Alice@Example.test")
            bob = Pgp.generate(null, "bob@example.test")
            carol = Pgp.generate("  ", "carol@example.test")
        }
    }

    private val text = "Hello, Bob.\r\nSee you at 5 — Alice".toByteArray()

    // ---- keys ----

    @Test
    fun generatedKeyDescribesItself() {
        val info = alice.info
        assertEquals(listOf("Alice Example <Alice@Example.test>"), info.userIds)
        assertEquals(listOf("alice@example.test"), info.emails)
        assertTrue(info.fingerprint.matches(Regex("[0-9A-F]{40}")))
        assertEquals(info.fingerprint.takeLast(16), "%016X".format(info.keyId))
        assertTrue(info.canEncrypt)
        assertTrue(info.isSecret)
        assertTrue(info.createdAtMillis in (before - 1000)..System.currentTimeMillis())
        assertTrue(alice.secretArmored.startsWith("-----BEGIN PGP PRIVATE KEY BLOCK-----"))
        assertTrue(alice.publicArmored.startsWith("-----BEGIN PGP PUBLIC KEY BLOCK-----"))
        assertFalse("armor shouldn't name the library", alice.publicArmored.contains("Version:"))
    }

    @Test
    fun userIdWithoutNameIsJustTheAddress() {
        assertEquals(listOf("<bob@example.test>"), bob.info.userIds)
        assertEquals(listOf("bob@example.test"), bob.info.emails)
        assertEquals(listOf("<carol@example.test>"), carol.info.userIds)
    }

    @Test
    fun publicArmorParsesBack() {
        val read = Pgp.readPublicKeys(alice.publicArmored.toByteArray()).single()
        assertEquals(alice.info.copy(isSecret = false), read.info)
        assertEquals(alice.publicArmored, read.armored)
    }

    @Test
    fun readPublicKeysFindsEveryKeyInAFile() {
        val file = "Keys attached.\n\n${alice.publicArmored}\nand\n${bob.publicArmored}\n-- \nsig"
        val read = Pgp.readPublicKeys(file.toByteArray())
        assertEquals(listOf(alice.info.fingerprint, bob.info.fingerprint), read.map { it.info.fingerprint })
    }

    @Test
    fun readPublicKeysAcceptsBinary() {
        val binary = TestMessages.dearmor(alice.publicArmored.toByteArray()) + TestMessages.dearmor(bob.publicArmored.toByteArray())
        val read = Pgp.readPublicKeys(binary)
        assertEquals(listOf(alice.info.fingerprint, bob.info.fingerprint), read.map { it.info.fingerprint })
    }

    @Test
    fun secretKeyInputYieldsItsPublicPart() {
        val read = Pgp.readPublicKeys(alice.secretArmored.toByteArray()).single()
        assertEquals(alice.info.copy(isSecret = false), read.info)
        assertTrue(read.armored.startsWith("-----BEGIN PGP PUBLIC KEY BLOCK-----"))
        assertEquals(read, Pgp.publicFromSecret(alice.secretArmored))
        assertEquals(alice.publicArmored, read.armored)
    }

    @Test
    fun readPublicKeysOnGarbageIsEmpty() {
        assertEquals(emptyList<PgpPublicKey>(), Pgp.readPublicKeys(ByteArray(0)))
        assertEquals(emptyList<PgpPublicKey>(), Pgp.readPublicKeys("not a key at all".toByteArray()))
        assertEquals(emptyList<PgpPublicKey>(), Pgp.readPublicKeys(ByteArray(4096).also { SecureRandom().nextBytes(it) }))
        val broken = alice.publicArmored.replace(Regex("(?s)\n\n.{200}"), "\n\nAAAA")
        assertEquals(emptyList<PgpPublicKey>(), Pgp.readPublicKeys(broken.toByteArray()))
    }

    @Test
    fun publicFromSecretRejectsNonKeys() {
        assertThrows(PgpException.Malformed::class.java) { Pgp.publicFromSecret("nope") }
        assertThrows(PgpException.Malformed::class.java) { Pgp.publicFromSecret(alice.publicArmored) }
    }

    // ---- round trips ----

    @Test
    fun roundTripText() {
        val armored = Pgp.encrypt(text, listOf(bob.publicArmored))
        val asText = String(armored)
        assertTrue(asText.startsWith("-----BEGIN PGP MESSAGE-----"))
        assertTrue(asText.trimEnd().endsWith("-----END PGP MESSAGE-----"))
        val opened = Pgp.decrypt(armored, listOf(bob.secretArmored))
        assertArrayEquals(text, opened.plain)
        assertEquals(PgpSignature.None, opened.signature)
    }

    @Test
    fun roundTripEmpty() {
        val opened = Pgp.decrypt(Pgp.encrypt(ByteArray(0), listOf(bob.publicArmored), alice.secretArmored), listOf(bob.secretArmored))
        assertEquals(0, opened.plain.size)
    }

    @Test
    fun roundTripTwoMegabytes() {
        val big = ByteArray(2 * 1024 * 1024).also { SecureRandom().nextBytes(it) }
        val opened = Pgp.decrypt(Pgp.encrypt(big, listOf(bob.publicArmored), alice.secretArmored), listOf(bob.secretArmored), listOf(alice.publicArmored))
        assertArrayEquals(big, opened.plain)
        assertTrue(opened.signature is PgpSignature.Good)
    }

    @Test
    fun binaryInputDecrypts() {
        val binary = TestMessages.dearmor(Pgp.encrypt(text, listOf(bob.publicArmored)))
        assertArrayEquals(text, Pgp.decrypt(binary, listOf(bob.secretArmored)).plain)
    }

    @Test
    fun armoredMessageInsideAMailBodyDecrypts() {
        val body = "Hi,\r\n\r\n" + String(Pgp.encrypt(text, listOf(bob.publicArmored))).replace("\n", "\r\n") + "\r\n-- \r\nSent from my phone\r\n"
        assertArrayEquals(text, Pgp.decrypt(body.toByteArray(), listOf(bob.secretArmored)).plain)
    }

    @Test
    fun uncompressedMessageDecrypts() {
        val message = TestMessages.build(text, bob.publicArmored, compress = false)
        assertArrayEquals(text, Pgp.decrypt(message, listOf(bob.secretArmored)).plain)
    }

    @Test
    fun eachOfTwoRecipientsCanDecrypt() {
        val armored = Pgp.encrypt(text, listOf(alice.publicArmored, bob.publicArmored))
        assertArrayEquals(text, Pgp.decrypt(armored, listOf(alice.secretArmored)).plain)
        assertArrayEquals(text, Pgp.decrypt(armored, listOf(bob.secretArmored)).plain)
        assertArrayEquals(text, Pgp.decrypt(armored, listOf(carol.secretArmored, bob.secretArmored)).plain)
    }

    @Test
    fun aThirdKeyGetsNoMatchingKey() {
        val armored = Pgp.encrypt(text, listOf(alice.publicArmored, bob.publicArmored))
        val noKey = PgpException.NoMatchingKey::class.java
        val thrown = assertThrows(noKey) { Pgp.decrypt(armored, listOf(carol.secretArmored)) }
        assertEquals(2, thrown.keyIdsHex.size)
        assertTrue(thrown.keyIdsHex.all { it.matches(Regex("[0-9A-F]{16}")) })
        // The message names the encryption subkeys, not the primary keys.
        assertFalse(thrown.keyIdsHex.contains(alice.info.fingerprint.takeLast(16)))
        assertThrows(PgpException.NoMatchingKey::class.java) { Pgp.decrypt(armored, emptyList()) }
    }

    @Test
    fun hiddenRecipientIsTriedWithEveryKey() {
        val message = TestMessages.build(text, bob.publicArmored, hideRecipient = true)
        assertArrayEquals(text, Pgp.decrypt(message, listOf(carol.secretArmored, bob.secretArmored)).plain)
        assertThrows(PgpException::class.java) { Pgp.decrypt(message, listOf(carol.secretArmored)) }
    }

    // ---- signatures ----

    @Test
    fun signedMessageIsGoodWithTheSignersFingerprint() {
        val armored = Pgp.encrypt(text, listOf(bob.publicArmored), alice.secretArmored)
        val opened = Pgp.decrypt(armored, listOf(bob.secretArmored), listOf(carol.publicArmored, alice.publicArmored))
        assertArrayEquals(text, opened.plain)
        assertEquals(PgpSignature.Good(alice.info.fingerprint, "Alice Example <Alice@Example.test>"), opened.signature)
    }

    @Test
    fun signedButSignerKeyNotSuppliedIsUnknownKey() {
        val armored = Pgp.encrypt(text, listOf(bob.publicArmored), alice.secretArmored)
        val expected = PgpSignature.UnknownKey(alice.info.fingerprint.takeLast(16))
        assertEquals(expected, Pgp.decrypt(armored, listOf(bob.secretArmored)).signature)
        assertEquals(expected, Pgp.decrypt(armored, listOf(bob.secretArmored), listOf(carol.publicArmored)).signature)
    }

    @Test
    fun signatureOverOtherBytesIsBad() {
        val message = TestMessages.build(text, bob.publicArmored, signer = alice.secretArmored, signedBytes = "Hello, Bob. Pay Mallory.".toByteArray())
        val opened = Pgp.decrypt(message, listOf(bob.secretArmored), listOf(alice.publicArmored))
        assertArrayEquals(text, opened.plain)
        assertEquals(PgpSignature.Bad, opened.signature)
    }

    // ---- refusing bad input ----

    @Test
    fun tamperedCiphertextIsMalformed() {
        val binary = TestMessages.dearmor(Pgp.encrypt(text, listOf(bob.publicArmored), alice.secretArmored))
        // The last bytes are the encrypted integrity hash; the middle is encrypted data; early on is the session key.
        for (position in listOf(binary.size - 1, binary.size - 30, binary.size / 2 + 150, 40)) {
            val tampered = binary.clone().also { it[position] = (it[position].toInt() xor 0x01).toByte() }
            assertThrows("byte $position", PgpException.Malformed::class.java) {
                Pgp.decrypt(tampered, listOf(bob.secretArmored), listOf(alice.publicArmored))
            }
        }
    }

    @Test
    fun truncatedCiphertextIsMalformed() {
        val binary = TestMessages.dearmor(Pgp.encrypt(text, listOf(bob.publicArmored)))
        assertThrows(PgpException.Malformed::class.java) { Pgp.decrypt(binary.copyOf(binary.size - 25), listOf(bob.secretArmored)) }
    }

    @Test
    fun messageWithoutIntegrityProtectionIsRefused() {
        val message = TestMessages.build(text, bob.publicArmored, integrity = false)
        val malformed = PgpException.Malformed::class.java
        val thrown = assertThrows(malformed) { Pgp.decrypt(message, listOf(bob.secretArmored)) }
        assertTrue(thrown.message!!.contains("integrity"))
    }

    @Test
    fun garbageIsMalformed() {
        val inputs = listOf(
            ByteArray(0),
            "just some text".toByteArray(),
            // Fixed seed: some random bytes happen to read as the start of a message, which made this test flaky.
            ByteArray(4096).also { java.util.Random(RandomSeed).nextBytes(it) },
            "-----BEGIN PGP MESSAGE-----\n\nnot base64 at all!!\n-----END PGP MESSAGE-----\n".toByteArray(),
            alice.publicArmored.toByteArray(),
        )
        for (input in inputs) {
            assertThrows(PgpException.Malformed::class.java) { Pgp.decrypt(input, listOf(bob.secretArmored)) }
        }
    }

    @Test
    fun encryptRejectsUnusableRecipients() {
        assertThrows(PgpException.UnusableKey::class.java) { Pgp.encrypt(text, emptyList()) }
        assertThrows(PgpException.UnusableKey::class.java) { Pgp.encrypt(text, listOf("garbage")) }
        assertThrows(PgpException.UnusableKey::class.java) { Pgp.encrypt(text, listOf(bob.publicArmored), "garbage") }
        val signOnly = TestMessages.withoutSubkeys(alice.publicArmored)
        assertFalse(Pgp.readPublicKeys(signOnly.toByteArray()).single().info.canEncrypt)
        assertThrows(PgpException.UnusableKey::class.java) { Pgp.encrypt(text, listOf(signOnly)) }
    }

    @Test
    fun subkeyNotBoundByThePrimaryIsNotUsed() {
        val forged = TestMessages.withForeignSubkey(alice.publicArmored, bob.publicArmored)
        assertEquals(alice.info.fingerprint, Pgp.readPublicKeys(forged.toByteArray()).single().info.fingerprint)
        assertFalse(Pgp.readPublicKeys(forged.toByteArray()).single().info.canEncrypt)
        assertThrows(PgpException.UnusableKey::class.java) { Pgp.encrypt(text, listOf(forged)) }
    }

    // ---- passphrases ----

    @Test
    fun importSecretWithRightAndWrongPassphrase() {
        val locked = TestMessages.withPassphrase(bob.secretArmored, "correct horse".toCharArray())
        assertThrows(PgpException.WrongPassphrase::class.java) { Pgp.importSecret(locked, "wrong".toCharArray()) }
        assertThrows(PgpException.WrongPassphrase::class.java) { Pgp.importSecret(locked, null) }
        assertThrows(PgpException.UnusableKey::class.java) { Pgp.decrypt(Pgp.encrypt(text, listOf(bob.publicArmored)), listOf(locked)) }

        val imported = Pgp.importSecret(locked, "correct horse".toCharArray())
        assertEquals(bob.info, imported.info)
        assertEquals(bob.publicArmored, imported.publicArmored)
        val armored = Pgp.encrypt(text, listOf(alice.publicArmored), imported.secretArmored)
        val opened = Pgp.decrypt(armored, listOf(alice.secretArmored), listOf(imported.publicArmored))
        assertEquals(PgpSignature.Good(bob.info.fingerprint, "<bob@example.test>"), opened.signature)
        assertArrayEquals(text, Pgp.decrypt(Pgp.encrypt(text, listOf(bob.publicArmored)), listOf(imported.secretArmored)).plain)
    }

    @Test
    fun importSecretWithoutPassphraseKeepsTheKey() {
        assertEquals(bob.info, Pgp.importSecret(bob.secretArmored, null).info)
        assertEquals(bob.info, Pgp.importSecret(bob.secretArmored, "ignored".toCharArray()).info)
        assertThrows(PgpException.Malformed::class.java) { Pgp.importSecret(bob.publicArmored, null) }
    }

    // ---- text helpers ----

    @Test
    fun armoredMessageIsFoundInSurroundingText() {
        val block = "-----BEGIN PGP MESSAGE-----\n\nhQGMA0\n=abcd\n-----END PGP MESSAGE-----"
        val mail = "On Monday Bob wrote:\n$block\nthanks\n-----BEGIN PGP MESSAGE-----\nsecond\n-----END PGP MESSAGE-----"
        assertTrue(Pgp.hasArmoredMessage(mail))
        assertEquals(block, Pgp.armoredMessage(mail))
        assertFalse(Pgp.hasArmoredMessage("no message here"))
        assertNull(Pgp.armoredMessage("-----BEGIN PGP MESSAGE-----\nnever ends"))
        assertNull(Pgp.armoredMessage("-----END PGP MESSAGE----- before -----BEGIN PGP MESSAGE-----"))
        assertFalse(Pgp.hasArmoredMessage(alice.publicArmored))
    }

    @Test
    fun armoredPublicKeyIsFoundInSurroundingText() {
        val mail = "My key:\n\n${alice.publicArmored}\nCheers\n${bob.publicArmored}"
        assertEquals(alice.publicArmored.trim(), Pgp.armoredPublicKey(mail))
        assertNull(Pgp.armoredPublicKey("nothing"))
        assertNull(Pgp.armoredPublicKey(alice.secretArmored))
    }

    @Test
    fun formatFingerprintGroupsInFours() {
        assertEquals("ABCD 1234 EF56 7890", Pgp.formatFingerprint("abcd1234ef567890"))
        assertEquals("ABCD 1234 EF", Pgp.formatFingerprint(" abcd 1234ef "))
        assertEquals("", Pgp.formatFingerprint(""))
        assertEquals(49, Pgp.formatFingerprint(alice.info.fingerprint).length)
    }
}

private const val RandomSeed = 20_261_128L
