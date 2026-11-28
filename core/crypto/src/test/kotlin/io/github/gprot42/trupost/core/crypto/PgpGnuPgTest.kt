package io.github.gprot42.trupost.core.crypto

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Interoperation with GnuPG, the program most correspondents use. Skipped where gpg isn't installed.
 * Every test gets its own empty keyring in a temporary directory; the real one is never touched.
 */
class PgpGnuPgTest {
    companion object {
        private lateinit var ours: PgpGeneratedKey

        @JvmStatic
        @BeforeClass
        fun makeKey() {
            assumeTrue("gpg is not installed", gpgWorks())
            ours = Pgp.generate("Our App", "app@example.test")
        }

        private fun gpgWorks(): Boolean = try {
            val process = ProcessBuilder("gpg", "--version").redirectErrorStream(true).start()
            process.inputStream.readBytes()
            process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0
        } catch (ignored: IOException) {
            false
        }
    }

    private class Result(val exit: Int, val output: String)

    private lateinit var home: File
    private val text = "Interop works.\nÄö€\n".toByteArray()

    @Before
    fun makeHome() {
        // Kept short: gpg-agent's socket lives here and socket paths have a small length limit.
        home = Files.createTempDirectory("gpg").toFile()
    }

    @After
    fun removeHome() {
        try {
            ProcessBuilder("gpgconf", "--homedir", home.path, "--kill", "all").redirectErrorStream(true).start().waitFor(20, TimeUnit.SECONDS)
        } catch (ignored: IOException) {
            // Nothing to stop.
        }
        home.deleteRecursively()
    }

    private fun gpg(vararg args: String, passphrase: String = ""): Result {
        val command = listOf("gpg", "--homedir", home.path, "--batch", "--yes", "--no-tty", "--pinentry-mode", "loopback", "--passphrase", passphrase) + args
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = String(process.inputStream.readBytes())
        if (!process.waitFor(120, TimeUnit.SECONDS)) process.destroyForcibly()
        return Result(process.exitValue(), output)
    }

    /** A failure here says something about this machine's gpg (sandbox, agent), not about our code. */
    private fun gpgSetUp(vararg args: String, passphrase: String = ""): String {
        val result = try {
            gpg(*args, passphrase = passphrase)
        } catch (e: IOException) {
            assumeNoException(e)
            throw e
        }
        assumeTrue("gpg ${args.first()} failed: ${result.output}", result.exit == 0)
        return result.output
    }

    private fun gpgEncrypt(recipient: String, plain: File, output: File): Result =
        gpg("--trust-model", "always", "--armor", "--recipient", recipient, "--output", output.path, "--encrypt", plain.path)

    private fun file(name: String, content: ByteArray = ByteArray(0)): File = File(home, name).also { it.writeBytes(content) }

    @Test
    fun gpgEncryptsToOurKeyAndWeDecrypt() {
        gpgSetUp("--import", file("ours.asc", ours.publicArmored.toByteArray()).path)
        val plain = file("plain.txt", text)
        val encrypted = File(home, "out.asc")
        val result = gpgEncrypt(ours.info.fingerprint, plain, encrypted)
        assertEquals(result.output, 0, result.exit)

        val opened = Pgp.decrypt(encrypted.readBytes(), listOf(ours.secretArmored))
        assertArrayEquals(text, opened.plain)
        assertEquals(PgpSignature.None, opened.signature)
    }

    /** Backups are `gpg --symmetric` files: GnuPG opens ours, and we open GnuPG's. */
    @Test
    fun passphraseFilesWorkBothWays() {
        val ours = file("backup.asc", PgpPassphrase.encrypt(text, "a long passphrase".toCharArray()).toByteArray())
        val opened = File(home, "opened.txt")
        val result = gpg("--output", opened.path, "--decrypt", ours.path, passphrase = "a long passphrase")
        assertEquals(result.output, 0, result.exit)
        assertArrayEquals(text, opened.readBytes())

        val theirs = File(home, "theirs.asc")
        gpgSetUp("--armor", "--symmetric", "--cipher-algo", "AES256", "--output", theirs.path, file("plain.txt", text).path, passphrase = "another one")
        assertArrayEquals(text, PgpPassphrase.decrypt(theirs.readBytes(), "another one".toCharArray()))
    }

    /**
     * GnuPG doesn't know OpenPGP's post-quantum algorithm (it has its own, different one). A key with the
     * post-quantum subkey must still import there and be encrypted to the old way, and that mail must open.
     */
    @Test
    fun gpgStillUsesAKeyThatHasAPostQuantumSubkey() {
        val upgraded = Pgp.addPostQuantum(ours.secretArmored)
        val imported = gpg("--import", file("upgraded.asc", upgraded.publicArmored.toByteArray()).path)
        assertEquals(imported.output, 0, imported.exit)
        val plain = file("plain.txt", text)
        val encrypted = File(home, "out.asc")
        val result = gpgEncrypt(upgraded.info.fingerprint, plain, encrypted)
        assertEquals(result.output, 0, result.exit)

        assertArrayEquals(text, Pgp.decrypt(encrypted.readBytes(), listOf(upgraded.secretArmored)).plain)
    }

    @Test
    fun gpgSignsAndEncryptsToOurKeyAndWeVerify() {
        gpgSetUp("--quick-generate-key", "Gpg Signer <signer@example.test>", "default", "default", "never")
        val theirs = Pgp.readPublicKeys(gpgSetUp("--armor", "--export", "signer@example.test").toByteArray()).single()
        gpgSetUp("--import", file("ours.asc", ours.publicArmored.toByteArray()).path)
        val encrypted = File(home, "out.gpg")
        val result = gpg(
            "--trust-model", "always", "--recipient", ours.info.fingerprint, "--local-user", "signer@example.test",
            "--output", encrypted.path, "--sign", "--encrypt", file("plain.txt", text).path,
        )
        assertEquals(result.output, 0, result.exit)

        val opened = Pgp.decrypt(encrypted.readBytes(), listOf(ours.secretArmored), listOf(theirs.armored))
        assertArrayEquals(text, opened.plain)
        assertEquals(PgpSignature.Good(theirs.info.fingerprint, "Gpg Signer <signer@example.test>"), opened.signature)
    }

    @Test
    fun weEncryptAndSignToGpgsKeyAndGpgVerifies() {
        gpgSetUp("--quick-generate-key", "Gpg User <gpg@example.test>", "default", "default", "never")
        val theirs = Pgp.readPublicKeys(gpgSetUp("--armor", "--export", "gpg@example.test").toByteArray()).single()
        assertEquals(listOf("gpg@example.test"), theirs.info.emails)
        assertTrue(theirs.info.canEncrypt)
        gpgSetUp("--import", file("ours.asc", ours.publicArmored.toByteArray()).path)

        val message = file("message.asc", Pgp.encrypt(text, listOf(theirs.armored), ours.secretArmored))
        val plain = File(home, "plain.out")
        val result = gpg("--status-fd", "1", "--output", plain.path, "--decrypt", message.path)
        assertEquals(result.output, 0, result.exit)
        assertArrayEquals(text, plain.readBytes())
        assertTrue(result.output, result.output.contains("[GNUPG:] GOODSIG ${ours.info.fingerprint.takeLast(16)} Our App <app@example.test>"))
        assertTrue(result.output, result.output.contains("[GNUPG:] VALIDSIG ${ours.info.fingerprint}"))
        assertTrue(result.output, result.output.contains("[GNUPG:] DECRYPTION_OKAY"))
        assertTrue(result.output, result.output.contains("[GNUPG:] GOODMDC"))
    }

    @Test
    fun weEncryptToAnRsaKeyFromGpg() {
        // With an algorithm named, gpg makes only the primary key; the encryption subkey is added separately.
        gpgSetUp("--quick-generate-key", "Rsa User <rsa@example.test>", "rsa3072", "default", "never")
        val primaryOnly = Pgp.readPublicKeys(gpgSetUp("--armor", "--export", "rsa@example.test").toByteArray()).single()
        assertFalse(primaryOnly.info.canEncrypt)
        gpgSetUp("--quick-add-key", primaryOnly.info.fingerprint, "rsa3072", "encr", "never")
        val theirs = Pgp.readPublicKeys(gpgSetUp("--armor", "--export", "rsa@example.test").toByteArray()).single()
        val message = file("message.asc", Pgp.encrypt(text, listOf(theirs.armored, ours.publicArmored)))
        val plain = File(home, "plain.out")
        val result = gpg("--output", plain.path, "--decrypt", message.path)
        assertEquals(result.output, 0, result.exit)
        assertArrayEquals(text, plain.readBytes())
    }

    @Test
    fun passphraseProtectedSecretKeyFromGpgImports() {
        val passphrase = "correct horse battery"
        gpgSetUp("--quick-generate-key", "Locked <locked@example.test>", "default", "default", "never", passphrase = passphrase)
        val exported = gpgSetUp("--armor", "--export-secret-keys", "locked@example.test", passphrase = passphrase)
        assertTrue(exported.contains("-----BEGIN PGP PRIVATE KEY BLOCK-----"))

        assertThrows(PgpException.WrongPassphrase::class.java) { Pgp.importSecret(exported, "wrong".toCharArray()) }
        assertThrows(PgpException.WrongPassphrase::class.java) { Pgp.importSecret(exported, null) }
        val imported = Pgp.importSecret(exported, passphrase.toCharArray())
        assertEquals(listOf("locked@example.test"), imported.info.emails)
        assertTrue(imported.info.isSecret)
        assertTrue(imported.info.canEncrypt)

        // The imported key must work with no passphrase: open what gpg encrypts to it, and sign as it.
        val encrypted = File(home, "out.asc")
        val encrypt = gpgEncrypt(imported.info.fingerprint, file("plain.txt", text), encrypted)
        assertEquals(encrypt.output, 0, encrypt.exit)
        assertArrayEquals(text, Pgp.decrypt(encrypted.readBytes(), listOf(imported.secretArmored)).plain)

        // To its own keys GnuPG 2.3 and later writes AEAD (OCB) packets rather than the classic kind; alterations must still be caught.
        val binary = TestMessages.dearmor(encrypted.readBytes())
        for (position in listOf(binary.size - 1, binary.size - 20, binary.size - 40)) {
            val tampered = binary.clone().also { it[position] = (it[position].toInt() xor 0x01).toByte() }
            assertThrows("byte $position", PgpException.Malformed::class.java) { Pgp.decrypt(tampered, listOf(imported.secretArmored)) }
        }

        val signed = Pgp.encrypt(text, listOf(ours.publicArmored), imported.secretArmored)
        val opened = Pgp.decrypt(signed, listOf(ours.secretArmored), listOf(imported.publicArmored))
        assertEquals(PgpSignature.Good(imported.info.fingerprint, "Locked <locked@example.test>"), opened.signature)
    }

    @Test
    fun gpgImportsOurSecretKey() {
        val result = gpg("--import", file("secret.asc", ours.secretArmored.toByteArray()).path)
        assertEquals(result.output, 0, result.exit)
        val listed = gpgSetUp("--with-colons", "--list-secret-keys")
        assertTrue(listed, listed.contains(ours.info.fingerprint))
        val check = gpg("--check-signatures", ours.info.fingerprint)
        assertEquals(check.output, 0, check.exit)
    }
}
