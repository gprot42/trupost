package io.github.gprot42.trupost.core.crypto.card

import io.github.gprot42.trupost.core.crypto.Pgp
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * A security key's mail against GnuPG: GnuPG encrypts to the card's certificate and the card opens it; the card
 * signs and GnuPG checks the signature. Skipped where gpg isn't installed. Each test has its own empty keyring.
 */
class CardGnuPgTest {
    private lateinit var home: File
    private val text = "From a security key.\nÄö€\n".toByteArray()

    @Before
    fun setUp() {
        assumeTrue("gpg is not installed", runCatching { run("gpg", "--version").first == 0 }.getOrDefault(false))
        home = Files.createTempDirectory("gpg").toFile()
    }

    @After
    fun tearDown() {
        if (!::home.isInitialized) return
        runCatching { run("gpgconf", "--homedir", home.path, "--kill", "all") }
        home.deleteRecursively()
    }

    private fun run(vararg command: String): Pair<Int, String> {
        val process = try {
            ProcessBuilder(*command).redirectErrorStream(true).start()
        } catch (e: IOException) {
            return -1 to e.message.orEmpty()
        }
        val output = String(process.inputStream.readBytes())
        if (!process.waitFor(120, TimeUnit.SECONDS)) process.destroyForcibly()
        return process.exitValue() to output
    }

    private fun gpg(vararg args: String): Pair<Int, String> =
        run("gpg", "--homedir", home.path, "--batch", "--yes", "--no-tty", "--pinentry-mode", "loopback", "--passphrase", "", *args)

    private fun file(name: String, content: ByteArray) = File(home, name).also { it.writeBytes(content) }

    @Test
    fun curve25519() = both(SoftCard.curve25519())

    @Test
    fun rsa() = both(SoftCard.rsa())

    @Test
    fun nistP256() = both(SoftCard.p256())

    private fun both(made: SoftCard.Companion.Made) {
        val client = OpenPgpCard(made.card()).apply { select() }
        val info = client.info()
        val key = Pgp.cardKey(made.publicArmored, info, client)
        val certificate = Pgp.readPublicKeys(made.publicArmored.toByteArray()).single()
        assertEquals(0, gpg("--import", file("card.asc", made.publicArmored.toByteArray()).path).first)

        // GnuPG encrypts to the card's key; the card opens it.
        val encrypted = File(home, "to-card.asc")
        val plain = file("plain.txt", text).path
        val sealed =
            gpg("--trust-model", "always", "--armor", "--recipient", certificate.info.fingerprint, "--output", encrypted.path, "--encrypt", plain)
        assertEquals(sealed.second, 0, sealed.first)
        client.verifyPin(SoftCard.PIN.toCharArray(), CardSlot.DECRYPT)
        assertArrayEquals(text, Pgp.decryptWithCard(encrypted.readBytes(), key).plain)

        // The card signs mail to a GnuPG user; GnuPG opens it and finds a good signature from the card's key.
        val made2 = gpg("--quick-generate-key", "Gpg Reader <reader@example.test>", "default", "default", "never")
        assumeTrue("gpg key generation failed: ${made2.second}", made2.first == 0)
        val reader = gpg("--armor", "--export", "reader@example.test").second
        client.verifyPin(SoftCard.PIN.toCharArray(), CardSlot.SIGN)
        val signed = file("signed.asc", Pgp.encryptSignedByCard(text, listOf(reader), key))
        val opened = File(home, "opened.txt")
        val result =
            gpg("--trust-model", "always", "--status-fd", "1", "--output", opened.path, "--decrypt", signed.path)
        assertEquals(result.second, 0, result.first)
        assertTrue(result.second, result.second.contains("[GNUPG:] GOODSIG"))
        assertTrue(result.second, result.second.contains("VALIDSIG"))
        assertArrayEquals(text, opened.readBytes())
    }
}
