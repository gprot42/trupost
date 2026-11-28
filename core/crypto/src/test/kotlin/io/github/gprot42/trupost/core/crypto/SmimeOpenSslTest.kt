package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.asn1.cms.CMSObjectIdentifiers
import org.bouncycastle.asn1.cms.ContentInfo
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * Interoperation with OpenSSL (or LibreSSL), which stands in for the mail programs correspondents use.
 * Skipped where openssl isn't installed; single tests are skipped where this openssl lacks what they need.
 */
class SmimeOpenSslTest {
    companion object {
        private lateinit var openSsl: SmimeOpenSsl
        private lateinit var all: SmimeFixtures.All
        private lateinit var alice: SmimeFixtures.Identity
        private lateinit var bob: SmimeFixtures.Identity
        private lateinit var ec: SmimeFixtures.Identity

        @JvmStatic
        @BeforeClass
        fun makeIdentities() {
            val found = SmimeFixtures.openSsl
            assumeTrue("openssl is not installed", found != null)
            openSsl = found!!
            all = SmimeFixtures.all
            alice = all.alice
            bob = all.bob
            ec = all.ec
            println("S/MIME interop tests use ${openSsl.version}")
        }
    }

    private val body = "Content-Type: text/plain; charset=utf-8\r\n\r\nInterop works.\r\nÄö€\r\n".toByteArray()
    private lateinit var work: File

    @Before
    fun makeWork() {
        work = File(SmimeFixtures.directory, "work").also { it.mkdirs() }
    }

    @After
    fun removeWork() {
        work.deleteRecursively()
    }

    private fun file(name: String, content: ByteArray? = null): File = File(work, name).also { if (content != null) it.writeBytes(content) }

    private fun openssl(vararg args: String): SmimeOpenSsl.Result = openSsl.run(work, *args)

    /** For steps where openssl makes test input: a failure says this openssl can't do it, not that our code is wrong. */
    private fun opensslCan(what: String, vararg args: String) {
        val result = openssl(*args)
        assumeTrue("this openssl can't $what: ${result.output}", result.exit == 0)
    }

    private val SmimeFixtures.Identity.cert: String get() = certFile!!.path
    private val SmimeFixtures.Identity.key: String get() = keyFile!!.path
    private val ca: String get() = all.caFile!!.path

    // ---- PKCS#12 ----

    private fun exportP12(name: String, password: String, vararg options: String): ByteArray {
        file("password.txt", password.toByteArray())
        opensslCan(
            "export PKCS#12 with ${options.joinToString(" ")}",
            "pkcs12", "-export", "-inkey", alice.key, "-in", alice.cert, "-certfile", ca, "-passout", "file:password.txt", "-out", name, *options,
        )
        return file(name).readBytes()
    }

    private fun assertIsAlice(p12: ByteArray, password: String) {
        assertArrayEquals(alice.certDer, Smime.identity(p12, password.toCharArray()).der)
        assertArrayEquals(all.caDer, Smime.identityChain(p12, password.toCharArray()).single().der)
        assertArrayEquals(body, Smime.decrypt(Smime.encrypt(body, listOf(alice.certDer)), p12, password.toCharArray()))
        assertThrows(SmimeException.WrongPassword::class.java) { Smime.identity(p12, "not it".toCharArray()) }
    }

    @Test
    fun opensModernPkcs12() {
        assertIsAlice(exportP12("modern.p12", "secret", "-keypbe", "aes-256-cbc", "-certpbe", "aes-256-cbc", "-macalg", "sha256"), "secret")
    }

    @Test
    fun opensLegacyPkcs12() {
        val options = if (openSsl.isLibreSsl) arrayOf("-keypbe", "PBE-SHA1-3DES", "-certpbe", "PBE-SHA1-RC2-40") else arrayOf("-legacy")
        assertIsAlice(exportP12("legacy.p12", "secret", *options), "secret")
    }

    @Test
    fun opensPkcs12WithPbmac1() {
        assertIsAlice(exportP12("pbmac1.p12", "secret", "-pbmac1_pbkdf2"), "secret")
    }

    @Test
    fun opensPkcs12WithAes128AndSha512() {
        assertIsAlice(exportP12("other.p12", "secret", "-keypbe", "aes-128-cbc", "-certpbe", "aes-128-cbc", "-macalg", "sha512", "-iter", "5000"), "secret")
    }

    @Test
    fun opensPkcs12WithPasswordBeyondAscii() {
        assertIsAlice(exportP12("utf8.p12", "pässwörd €"), "pässwörd €")
        val options = if (openSsl.isLibreSsl) arrayOf("-keypbe", "PBE-SHA1-3DES", "-certpbe", "PBE-SHA1-RC2-40") else arrayOf("-legacy")
        assertIsAlice(exportP12("utf8-legacy.p12", "pässwörd €", *options), "pässwörd €")
    }

    @Test
    fun opensPkcs12WithEmptyPassword() {
        opensslCan(
            "export PKCS#12 with an empty password",
            "pkcs12", "-export", "-inkey", alice.key, "-in", alice.cert, "-certfile", ca, "-passout", "pass:", "-out", "empty.p12",
        )
        assertIsAlice(file("empty.p12").readBytes(), "")
    }

    @Test
    fun opensPkcs12WithoutMac() {
        assertIsAlice(exportP12("nomac.p12", "secret", "-nomac"), "secret")
    }

    @Test
    fun opensPkcs12WithoutChainAndWithKeyLast() {
        opensslCan("export PKCS#12", "pkcs12", "-export", "-inkey", alice.key, "-in", alice.cert, "-passout", "pass:secret", "-out", "bare.p12")
        val bare = file("bare.p12").readBytes()

        assertArrayEquals(alice.certDer, Smime.identity(bare, "secret".toCharArray()).der)
        assertEquals(emptyList<SmimeCert>(), Smime.identityChain(bare, "secret".toCharArray()))
    }

    @Test
    fun fingerprintMatchesOpenSsl() {
        val result = openssl("x509", "-in", alice.cert, "-noout", "-fingerprint", "-sha256")
        assertEquals(result.output, 0, result.exit)
        val theirs = result.output.substringAfter('=').trim().replace(":", "").uppercase()

        assertEquals(theirs, Smime.identity(alice.p12, alice.password).info.fingerprintSha256)
        assertEquals(theirs, Smime.readCertificates(alice.certFile!!.readBytes()).single().info.fingerprintSha256)
    }

    @Test
    fun readsOpenSslCertificateBundles() {
        opensslCan("write PKCS#7", "crl2pkcs7", "-nocrl", "-certfile", alice.cert, "-certfile", ca, "-outform", "DER", "-out", "certs.p7b")
        opensslCan("write PKCS#7", "crl2pkcs7", "-nocrl", "-certfile", alice.cert, "-certfile", ca, "-out", "certs.pem")
        val expected = listOf(alice.certDer, all.caDer).map { Smime.readCertificates(it).single().info.fingerprintSha256 }.toSet()

        for (name in listOf("certs.p7b", "certs.pem")) {
            assertEquals(expected, Smime.readCertificates(file(name).readBytes()).map { it.info.fingerprintSha256 }.toSet())
            assertEquals(SmimeKind.CERTS_ONLY, Smime.kind(file(name).readBytes()))
        }
        val bundle = alice.certFile!!.readBytes() + all.caFile!!.readBytes()
        assertEquals(2, Smime.readCertificates(bundle).size)
    }

    // ---- encryption ----

    /** [keyOptions] are openssl's "-keyopt" values for the recipient, e.g. "rsa_padding_mode:oaep". */
    private fun opensslEncrypts(
        recipient: SmimeFixtures.Identity,
        cipher: String,
        vararg keyOptions: String,
        command: String = "cms",
        outform: String = "DER",
        keyId: Boolean = false,
    ): ByteArray {
        file("plain.eml", body)
        val to = if (command == "cms") {
            listOfNotNull("-keyid".takeIf { keyId }, "-recip", recipient.cert) + keyOptions.flatMap { listOf("-keyopt", it) }
        } else {
            listOf(recipient.cert)
        }
        opensslCan(
            "encrypt with $cipher ${keyOptions.joinToString(" ")}",
            command, "-encrypt", "-binary", "-in", "plain.eml", "-outform", outform, "-out", "encrypted.p7m", cipher, *to.toTypedArray(),
        )
        return file("encrypted.p7m").readBytes()
    }

    private fun assertWeDecrypt(encrypted: ByteArray, recipient: SmimeFixtures.Identity) {
        assertEquals(SmimeKind.ENVELOPED, Smime.kind(encrypted))
        assertArrayEquals(body, Smime.decrypt(encrypted, recipient.p12, recipient.password))
        assertThrows(SmimeException.NoMatchingKey::class.java) { Smime.decrypt(encrypted, all.carol.p12, all.carol.password) }
    }

    @Test
    fun openSslEncryptsAndWeDecrypt() {
        assertWeDecrypt(opensslEncrypts(alice, "-aes-256-cbc"), alice)
        assertWeDecrypt(opensslEncrypts(bob, "-aes-128-cbc"), bob)
    }

    @Test
    fun openSslSmimeCommandEncryptsWithTripleDesAndWeDecrypt() {
        assertWeDecrypt(opensslEncrypts(alice, "-des3", command = "smime"), alice)
    }

    @Test
    fun openSslEncryptsAsPemOrMimeBase64AndWeDecrypt() {
        assertWeDecrypt(opensslEncrypts(alice, "-aes-256-cbc", outform = "PEM"), alice)
        // The base64 body of the S/MIME message openssl writes, as a mail client hands it over undecoded.
        val mime = String(opensslEncrypts(alice, "-aes-256-cbc", outform = "SMIME")).replace("\r\n", "\n")
        assertWeDecrypt(mime.substringAfter("\n\n").toByteArray(), alice)
    }

    @Test
    fun openSslEncryptsBySubjectKeyIdentifierAndWeDecrypt() {
        assertWeDecrypt(opensslEncrypts(alice, "-aes-256-cbc", keyId = true), alice)
    }

    @Test
    fun openSslEncryptsToTwoAndEachDecrypts() {
        file("plain.eml", body)
        opensslCan("encrypt", "cms", "-encrypt", "-binary", "-in", "plain.eml", "-outform", "DER", "-out", "two.p7m", "-aes-256-cbc", bob.cert, alice.cert)
        assertWeDecrypt(file("two.p7m").readBytes(), alice)
        assertWeDecrypt(file("two.p7m").readBytes(), bob)
    }

    @Test
    fun openSslEncryptsWithOaepAndWeDecrypt() {
        assertWeDecrypt(opensslEncrypts(alice, "-aes-256-cbc", "rsa_padding_mode:oaep"), alice)
        assertWeDecrypt(opensslEncrypts(alice, "-aes-256-cbc", "rsa_padding_mode:oaep", "rsa_oaep_md:sha256"), alice)
    }

    /** Old OpenSSL and LibreSSL put AES-GCM into a plain EnvelopedData without the authentication tag, which nothing can open. */
    private fun authEnveloped(encrypted: ByteArray): ByteArray {
        val type = ContentInfo.getInstance(encrypted).contentType
        assumeTrue("this openssl doesn't write AuthEnvelopedData", type == CMSObjectIdentifiers.authEnvelopedData)
        return encrypted
    }

    @Test
    fun openSslEncryptsWithAesGcmAndWeDecrypt() {
        assertWeDecrypt(authEnveloped(opensslEncrypts(alice, "-aes-256-gcm")), alice)
        assertWeDecrypt(authEnveloped(opensslEncrypts(bob, "-aes-128-gcm", "rsa_padding_mode:oaep", "rsa_oaep_md:sha256")), bob)
    }

    @Test
    fun openSslEncryptsToEcKeyAndWeDecrypt() {
        assertWeDecrypt(opensslEncrypts(ec, "-aes-256-cbc"), ec)
        assertWeDecrypt(opensslEncrypts(ec, "-aes-128-cbc", "ecdh_kdf_md:sha384"), ec)
    }

    @Test
    fun openSslEncryptsToEcKeyWithAesGcmAndWeDecrypt() {
        assertWeDecrypt(authEnveloped(opensslEncrypts(ec, "-aes-256-gcm")), ec)
    }

    private fun assertOpenSslDecrypts(reader: SmimeFixtures.Identity, others: List<SmimeFixtures.Identity>, command: String = "cms") {
        file("ours.p7m", Smime.encrypt(body, (others + reader).map { it.certDer }))
        val result = openssl(
            command, "-decrypt", "-binary", "-inform", "DER", "-in", "ours.p7m", "-recip", reader.cert, "-inkey", reader.key, "-out", "opened.eml",
        )
        assertEquals("${reader.name}: ${result.output}", 0, result.exit)
        assertArrayEquals(reader.name, body, file("opened.eml").readBytes())
    }

    @Test
    fun weEncryptAndOpenSslDecrypts() {
        assertOpenSslDecrypts(alice, emptyList())
        assertOpenSslDecrypts(alice, listOf(bob))
        assertOpenSslDecrypts(bob, listOf(alice))
        assertOpenSslDecrypts(all.carol, listOf(alice, bob))
    }

    @Test
    fun weEncryptToEcKeyAndOpenSslDecrypts() {
        // Only an openssl that can itself encrypt to an EC certificate can be expected to read such a message.
        opensslEncrypts(ec, "-aes-256-cbc")
        assertOpenSslDecrypts(ec, emptyList())
        assertOpenSslDecrypts(ec, listOf(alice))
        assertOpenSslDecrypts(alice, listOf(ec))
    }

    @Test
    fun weEncryptAndOpenSslSmimeCommandDecrypts() {
        assertOpenSslDecrypts(alice, listOf(bob), command = "smime")
    }

    // ---- signatures ----

    @Test
    fun weSignAndOpenSslVerifies() {
        for (signer in listOf(alice, bob, ec)) {
            file("body.eml", body)
            file("ours.p7s", Smime.signDetached(body, signer.p12, signer.password))
            val result = openssl(
                "cms", "-verify", "-binary", "-inform", "DER", "-in", "ours.p7s", "-content", "body.eml", "-CAfile", ca, "-purpose", "smimesign",
                "-out", "verified.eml", "-signer", "signer.pem",
            )
            assertEquals("${signer.name}: ${result.output}", 0, result.exit)
            assertArrayEquals(body, file("verified.eml").readBytes())
            assertArrayEquals("openssl names the same signer", signer.certDer, Smime.readCertificates(file("signer.pem").readBytes()).single().der)
        }
    }

    @Test
    fun weSignAndOpenSslRejectsChangedContent() {
        file("body.eml", body + "PS\r\n".toByteArray())
        file("ours.p7s", Smime.signDetached(body, alice.p12, alice.password))
        val result = openssl(
            "cms", "-verify", "-binary", "-inform", "DER", "-in", "ours.p7s", "-content", "body.eml", "-CAfile", ca, "-out", "verified.eml",
        )
        assertTrue(result.output, result.exit != 0)
    }

    @Test
    fun ourSignatureShowsItsAttributesToOpenSsl() {
        file("ours.p7s", Smime.signDetached(body, alice.p12, alice.password))
        val result = openssl("cms", "-cmsout", "-print", "-noout", "-inform", "DER", "-in", "ours.p7s")
        assumeTrue("this openssl can't print CMS", result.exit == 0)
        for (expected in listOf("signingTime", "S/MIME Capabilities", "sha256", "aes-256-cbc")) {
            assertTrue("$expected is missing in:\n${result.output}", result.output.contains(expected, ignoreCase = true))
        }
    }

    private fun opensslSigns(signer: SmimeFixtures.Identity, vararg options: String): ByteArray {
        file("body.eml", body)
        opensslCan(
            "sign with ${options.joinToString(" ")}",
            "cms", "-sign", "-binary", "-in", "body.eml", "-signer", signer.cert, "-inkey", signer.key, "-certfile", ca,
            "-outform", "DER", "-out", "theirs.p7s", *options,
        )
        return file("theirs.p7s").readBytes()
    }

    private fun assertSignedBy(signer: SmimeFixtures.Identity, verified: SmimeVerified) {
        assertTrue(verified.valid)
        assertArrayEquals(signer.certDer, verified.signer?.der)
        assertArrayEquals(signer.certDer, verified.certificates.first().der)
        assertEquals(2, verified.certificates.size)
        assertArrayEquals(all.caDer, verified.certificates[1].der)
    }

    @Test
    fun openSslSignsDetachedAndWeVerify() {
        for (signer in listOf(alice, bob, ec)) {
            val signature = opensslSigns(signer)
            assertEquals(SmimeKind.SIGNED, Smime.kind(signature))
            assertSignedBy(signer, Smime.verifyDetached(body, signature))

            val changed = Smime.verifyDetached(body + 0, signature)
            assertFalse(changed.valid)
            assertArrayEquals(signer.certDer, changed.signer?.der)
        }
    }

    @Test
    fun openSslSignsOpaqueAndWeVerify() {
        for (signer in listOf(alice, ec)) {
            val signed = opensslSigns(signer, "-nodetach")
            assertEquals(SmimeKind.SIGNED, Smime.kind(signed))
            val (content, verified) = Smime.verifyOpaque(signed)
            assertArrayEquals(body, content)
            assertSignedBy(signer, verified)
        }
    }

    @Test
    fun openSslSmimeCommandSignsAndWeVerify() {
        file("body.eml", body)
        opensslCan(
            "sign",
            "smime", "-sign", "-binary", "-in", "body.eml", "-signer", alice.cert, "-inkey", alice.key, "-certfile", ca,
            "-outform", "PEM", "-out", "theirs.pem",
        )
        assertSignedBy(alice, Smime.verifyDetached(body, file("theirs.pem").readBytes()))
    }

    @Test
    fun openSslSignsWithoutAttributesAndWeVerify() {
        assertSignedBy(alice, Smime.verifyDetached(body, opensslSigns(alice, "-noattr")))
        assertFalse(Smime.verifyDetached(body + 0, opensslSigns(alice, "-noattr")).valid)
    }

    @Test
    fun openSslSignsWithSha512AndWeVerify() {
        assertSignedBy(bob, Smime.verifyDetached(body, opensslSigns(bob, "-md", "sha512")))
    }

    @Test
    fun openSslSignsWithRsaPssAndWeVerify() {
        val signature = opensslSigns(alice, "-keyopt", "rsa_padding_mode:pss")
        assertSignedBy(alice, Smime.verifyDetached(body, signature))
        assertFalse(Smime.verifyDetached(body + 0, signature).valid)
    }

    @Test
    fun openSslSignsWithoutCertificatesAndWeCannotCheck() {
        file("body.eml", body)
        opensslCan(
            "sign without certificates",
            "cms", "-sign", "-binary", "-nocerts", "-in", "body.eml", "-signer", alice.cert, "-inkey", alice.key, "-outform", "DER", "-out", "bare.p7s",
        )
        val verified = Smime.verifyDetached(body, file("bare.p7s").readBytes())

        assertFalse(verified.valid)
        assertEquals(null, verified.signer)
    }

    @Test
    fun twoOpenSslSignersBothHaveToBeRight() {
        file("body.eml", body)
        opensslCan(
            "sign with two signers",
            "cms", "-sign", "-binary", "-in", "body.eml", "-signer", alice.cert, "-inkey", alice.key, "-signer", bob.cert, "-inkey", bob.key,
            "-outform", "DER", "-out", "two.p7s",
        )
        val verified = Smime.verifyDetached(body, file("two.p7s").readBytes())

        assertTrue(verified.valid)
        assertEquals(2, verified.certificates.size)
        assertArrayEquals(verified.signer?.der, verified.certificates.first().der)
    }
}
