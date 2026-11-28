package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.cms.CMSAttributes
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers
import org.bouncycastle.asn1.cms.ContentInfo
import org.bouncycastle.asn1.cms.SignedData
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.smime.SMIMEAttributes
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cms.CMSAbsentContent
import org.bouncycastle.cms.CMSAlgorithm
import org.bouncycastle.cms.CMSAuthEnvelopedDataGenerator
import org.bouncycastle.cms.CMSEnvelopedData
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.bc.BcCMSContentEncryptorBuilder
import org.bouncycastle.cms.bc.BcRSAKeyTransRecipientInfoGenerator
import org.bouncycastle.operator.OutputAEADEncryptor
import org.bouncycastle.util.CollectionStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.math.BigInteger
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Random

/**
 * What [Smime] does on its own. The identities come from openssl when it is installed and from Bouncy Castle
 * otherwise; see [SmimeOpenSslTest] for working with messages another program wrote.
 */
class SmimeTest {
    companion object {
        private lateinit var all: SmimeFixtures.All
        private lateinit var alice: SmimeFixtures.Identity
        private lateinit var bob: SmimeFixtures.Identity
        private lateinit var carol: SmimeFixtures.Identity
        private lateinit var ec: SmimeFixtures.Identity

        @JvmStatic
        @BeforeClass
        fun makeIdentities() {
            all = SmimeFixtures.all
            alice = all.alice
            bob = all.bob
            carol = all.carol
            ec = all.ec
        }
    }

    private val text = "Content-Type: text/plain; charset=utf-8\r\n\r\nGrüße, S/MIME.\r\n".toByteArray()
    private val garbage = "This is not ASN.1 at all, just some text that is long enough.".toByteArray()

    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02X".format(it) }

    private fun pem(label: String, der: ByteArray) =
        "-----BEGIN $label-----\n${Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)}\n-----END $label-----\n"

    private fun base64(der: ByteArray) = Base64.getMimeEncoder().encode(der)

    /** The same SignedData with a part replaced: the signature stays what it was. */
    private fun rebuilt(signature: ByteArray, content: ByteArray? = null, dropCertificates: Boolean = false): ByteArray {
        val signed = SignedData.getInstance(ContentInfo.getInstance(signature).content)
        val encapsulated = content?.let { ContentInfo(CMSObjectIdentifiers.data, DEROctetString(it)) } ?: signed.encapContentInfo
        val certificates = signed.certificates.takeUnless { dropCertificates }
        val changed = SignedData(signed.digestAlgorithms, encapsulated, certificates, signed.crLs, signed.signerInfos)
        return ContentInfo(CMSObjectIdentifiers.signedData, changed).getEncoded(ASN1Encoding.DER)
    }

    private fun certsOnly(vararg ders: ByteArray): ByteArray {
        val generator = CMSSignedDataGenerator()
        generator.addCertificates(CollectionStore(ders.map(::X509CertificateHolder)))
        return generator.generate(CMSAbsentContent()).encoded
    }

    // ---- identities and certificates ----

    @Test
    fun identityReportsWhatTheCertificateSays() {
        val identity = Smime.identity(alice.p12, alice.password)
        val platform = CertificateFactory.getInstance("X.509").generateCertificate(alice.certDer.inputStream()) as X509Certificate
        val info = identity.info

        assertArrayEquals(alice.certDer, identity.der)
        assertEquals("C=DE,O=Smime Test,CN=Alice", info.subject)
        assertEquals("C=DE,O=Smime Test,CN=Smime Test CA", info.issuer)
        assertEquals(listOf("alice@example.test"), info.emails)
        assertEquals(platform.serialNumber, BigInteger(info.serialHex, 16))
        assertEquals(info.serialHex.uppercase(), info.serialHex)
        assertEquals(platform.notBefore.time, info.notBeforeMillis)
        assertEquals(platform.notAfter.time, info.notAfterMillis)
        assertTrue(System.currentTimeMillis() in info.notBeforeMillis..info.notAfterMillis)
        assertEquals(sha256(alice.certDer), info.fingerprintSha256)
        assertTrue(info.canEncrypt)
        assertTrue(info.canSign)
        assertFalse(info.isCa)
        assertFalse(info.selfSigned)
    }

    @Test
    fun identityChainIsTheAuthority() {
        val chain = Smime.identityChain(alice.p12, alice.password)

        assertEquals(1, chain.size)
        assertArrayEquals(all.caDer, chain.single().der)
        val info = chain.single().info
        assertTrue(info.isCa)
        assertTrue(info.selfSigned)
        assertFalse("keyUsage is certificate signing only", info.canEncrypt)
        assertFalse(info.canSign)
        assertEquals(emptyList<String>(), info.emails)
    }

    @Test
    fun everyKeySizeAndKindOpens() {
        for (identity in listOf(bob, carol, ec)) {
            val read = Smime.identity(identity.p12, identity.password)
            assertArrayEquals(identity.name, identity.certDer, read.der)
            assertEquals(listOf(identity.email.lowercase()), read.info.emails)
            assertTrue(identity.name, read.info.canSign)
            assertTrue(identity.name, read.info.canEncrypt)
        }
    }

    @Test
    fun wrongPasswordIsToldApartFromDamage() {
        assertThrows(SmimeException.WrongPassword::class.java) { Smime.identity(alice.p12, "wrong".toCharArray()) }
        assertThrows(SmimeException.WrongPassword::class.java) { Smime.identity(alice.p12, CharArray(0)) }
        assertThrows(SmimeException.WrongPassword::class.java) { Smime.identityChain(alice.p12, "wrong".toCharArray()) }
        assertThrows(SmimeException.WrongPassword::class.java) { Smime.decrypt(Smime.encrypt(text, listOf(alice.certDer)), alice.p12, "wrong".toCharArray()) }
        assertThrows(SmimeException.WrongPassword::class.java) { Smime.signDetached(text, alice.p12, "wrong".toCharArray()) }

        assertThrows(SmimeException.Malformed::class.java) { Smime.identity(garbage, alice.password) }
        assertThrows(SmimeException.Malformed::class.java) { Smime.identity(ByteArray(0), alice.password) }
        assertThrows(SmimeException.Malformed::class.java) { Smime.identity(alice.p12.copyOf(alice.p12.size / 2), alice.password) }
        assertThrows(SmimeException.Malformed::class.java) { Smime.identity(alice.certDer, alice.password) }
    }

    @Test
    fun damagedPkcs12NeverEscapesAsAnotherException() {
        val random = Random(7)
        repeat(200) {
            val damaged = alice.p12.copyOf()
            damaged[random.nextInt(damaged.size)] = random.nextInt().toByte()
            try {
                Smime.identity(damaged, alice.password)
            } catch (expected: SmimeException) {
                // Either is a fair answer, depending on where the damage is.
            }
        }
    }

    @Test
    fun readsCertificatesInEveryForm() {
        fun ders(data: ByteArray) = Smime.readCertificates(data).map { sha256(it.der) }
        val a = sha256(alice.certDer)
        val ca = sha256(all.caDer)

        assertEquals(listOf(a), ders(alice.certDer))
        assertEquals(listOf(a), ders(pem("CERTIFICATE", alice.certDer).toByteArray()))
        assertEquals(listOf(a), ders(base64(alice.certDer)))
        val bundle = "Bag Attributes\n" + pem("CERTIFICATE", alice.certDer) + "\nsubject=…\n" + pem("CERTIFICATE", all.caDer)
        assertEquals(listOf(a, ca), ders(bundle.toByteArray()))
        assertEquals(setOf(a, ca), ders(certsOnly(alice.certDer, all.caDer)).toSet())
        assertEquals(setOf(a, ca), ders(pem("PKCS7", certsOnly(alice.certDer, all.caDer)).toByteArray()).toSet())
        assertEquals(setOf(a, ca), ders(base64(certsOnly(alice.certDer, all.caDer))).toSet())
        assertEquals(setOf(a, ca), ders(Smime.signDetached(text, alice.p12, alice.password)).toSet())

        assertEquals(emptyList<String>(), ders(garbage))
        assertEquals(emptyList<String>(), ders(ByteArray(0)))
        assertEquals(emptyList<String>(), ders(alice.certDer.copyOf(100)))
        assertEquals(emptyList<String>(), ders(alice.p12))
        assertEquals(emptyList<String>(), ders(pem("CERTIFICATE", garbage).toByteArray()))
    }

    // ---- encryption ----

    @Test
    fun encryptsAndDecrypts() {
        val large = ByteArray(1024 * 1024).also { Random(1).nextBytes(it) }
        for (content in listOf(text, ByteArray(0), large)) {
            val enveloped = Smime.encrypt(content, listOf(alice.certDer))
            assertEquals(0x30.toByte(), enveloped[0])
            assertArrayEquals(content, Smime.decrypt(enveloped, alice.p12, alice.password))
        }
    }

    @Test
    fun encryptsWithAes256AndPkcs1() {
        val enveloped = CMSEnvelopedData(Smime.encrypt(text, listOf(alice.certDer)))

        assertEquals(NISTObjectIdentifiers.id_aes256_CBC.id, enveloped.encryptionAlgOID)
        assertEquals(PKCSObjectIdentifiers.rsaEncryption.id, enveloped.recipientInfos.recipients.single().keyEncryptionAlgOID)
    }

    @Test
    fun eachRecipientDecryptsAndNobodyElse() {
        val enveloped = Smime.encrypt(text, listOf(alice.certDer, bob.certDer, ec.certDer))

        for (reader in listOf(alice, bob, ec)) assertArrayEquals(reader.name, text, Smime.decrypt(enveloped, reader.p12, reader.password))
        assertThrows(SmimeException.NoMatchingKey::class.java) { Smime.decrypt(enveloped, carol.p12, carol.password) }
    }

    @Test
    fun decryptAcceptsTextForms() {
        val enveloped = Smime.encrypt(text, listOf(carol.certDer))

        assertArrayEquals(text, Smime.decrypt(base64(enveloped), carol.p12, carol.password))
        assertArrayEquals(text, Smime.decrypt(pem("PKCS7", enveloped).toByteArray(), carol.p12, carol.password))
    }

    @Test
    fun recipientCertificatesMayBePem() {
        val enveloped = Smime.encrypt(text, listOf(pem("CERTIFICATE", bob.certDer).toByteArray()))

        assertArrayEquals(text, Smime.decrypt(enveloped, bob.p12, bob.password))
    }

    @Test
    fun refusesCertificatesItCannotEncryptTo() {
        assertThrows(SmimeException.UnusableCertificate::class.java) { Smime.encrypt(text, listOf(alice.certDer, all.caDer)) }
        assertThrows(SmimeException.UnusableCertificate::class.java) { Smime.encrypt(text, listOf(garbage)) }
        assertThrows(SmimeException.UnusableCertificate::class.java) { Smime.encrypt(text, emptyList()) }
    }

    @Test
    fun damagedOrForeignDataIsMalformed() {
        val enveloped = Smime.encrypt(text, listOf(alice.certDer))

        assertThrows(SmimeException.Malformed::class.java) { Smime.decrypt(garbage, alice.p12, alice.password) }
        assertThrows(SmimeException.Malformed::class.java) { Smime.decrypt(ByteArray(0), alice.p12, alice.password) }
        assertThrows(SmimeException.Malformed::class.java) { Smime.decrypt(enveloped.copyOf(enveloped.size - 40), alice.p12, alice.password) }
        assertThrows(SmimeException.Malformed::class.java) { Smime.decrypt(Smime.signDetached(text, alice.p12, alice.password), alice.p12, alice.password) }
    }

    @Test
    fun decryptsAesGcmAndNoticesTampering() {
        val generator = CMSAuthEnvelopedDataGenerator()
        generator.addRecipientInfoGenerator(BcRSAKeyTransRecipientInfoGenerator(X509CertificateHolder(alice.certDer)))
        val encryptor = BcCMSContentEncryptorBuilder(CMSAlgorithm.AES256_GCM).build() as OutputAEADEncryptor
        val enveloped = generator.generate(CMSProcessableByteArray(text), encryptor).encoded

        assertEquals(SmimeKind.ENVELOPED, Smime.kind(enveloped))
        assertArrayEquals(text, Smime.decrypt(enveloped, alice.p12, alice.password))
        assertThrows(SmimeException.NoMatchingKey::class.java) { Smime.decrypt(enveloped, bob.p12, bob.password) }

        // The authentication tag is the last thing in the structure, the ciphertext just before it.
        for (fromEnd in listOf(1, 30)) {
            val tampered = enveloped.copyOf().also { it[it.size - fromEnd] = (it[it.size - fromEnd] + 1).toByte() }
            assertThrows(SmimeException.Malformed::class.java) { Smime.decrypt(tampered, alice.p12, alice.password) }
        }
    }

    // ---- signatures ----

    @Test
    fun signsAndVerifies() {
        for (signer in listOf(alice, carol, ec)) {
            val signature = Smime.signDetached(text, signer.p12, signer.password)
            val verified = Smime.verifyDetached(text, signature)

            assertTrue(signer.name, verified.valid)
            assertArrayEquals(signer.certDer, verified.signer?.der)
            assertEquals(listOf(signer.email.lowercase()), verified.signer?.info?.emails)
            assertEquals(listOf(sha256(signer.certDer), sha256(all.caDer)), verified.certificates.map { it.info.fingerprintSha256 })
            assertTrue(Smime.verifyDetached(text, base64(signature)).valid)
        }
    }

    @Test
    fun changedContentIsNotValid() {
        val signature = Smime.signDetached(text, alice.p12, alice.password)

        for (changed in listOf(text + '\n'.code.toByte(), text.copyOf(text.size - 1), ByteArray(0))) {
            val verified = Smime.verifyDetached(changed, signature)
            assertFalse(verified.valid)
            assertArrayEquals("the claimed signer is still reported", alice.certDer, verified.signer?.der)
        }
    }

    @Test
    fun changedSignatureIsNotValid() {
        val signature = Smime.signDetached(text, alice.p12, alice.password)
        // The signature value is the last field of the only SignerInfo.
        val changed = signature.copyOf().also { it[it.size - 5] = (it[it.size - 5] + 1).toByte() }

        assertFalse(Smime.verifyDetached(text, changed).valid)
    }

    @Test
    fun signatureFromAnotherCertificateIsNotValid() {
        // Bob's certificate swapped in for Alice's: the signer is no longer in the message.
        val signature = Smime.signDetached(text, alice.p12, alice.password)
        val signed = SignedData.getInstance(ContentInfo.getInstance(signature).content)
        val others = SignedData.getInstance(ContentInfo.getInstance(Smime.signDetached(text, bob.p12, bob.password)).content).certificates
        val swapped = ContentInfo(
            CMSObjectIdentifiers.signedData,
            SignedData(signed.digestAlgorithms, signed.encapContentInfo, others, null, signed.signerInfos),
        ).getEncoded(ASN1Encoding.DER)

        val verified = Smime.verifyDetached(text, swapped)
        assertFalse(verified.valid)
        assertNull(verified.signer)
        assertEquals(2, verified.certificates.size)
    }

    @Test
    fun signatureWithoutCertificatesCannotBeChecked() {
        val verified = Smime.verifyDetached(text, rebuilt(Smime.signDetached(text, alice.p12, alice.password), dropCertificates = true))

        assertFalse(verified.valid)
        assertNull(verified.signer)
        assertEquals(emptyList<SmimeCert>(), verified.certificates)
    }

    @Test
    fun signatureIsDetachedSha256WithTheUsualAttributes() {
        val signed = CMSSignedData(Smime.signDetached(text, alice.p12, alice.password))
        val signer = signed.signerInfos.signers.single()

        assertNull(signed.signedContent)
        assertEquals(NISTObjectIdentifiers.id_sha256.id, signer.digestAlgOID)
        assertNotNull(signer.signedAttributes.get(CMSAttributes.signingTime))
        assertNotNull(signer.signedAttributes.get(CMSAttributes.messageDigest))
        assertNotNull(signer.signedAttributes.get(SMIMEAttributes.smimeCapabilities))
        assertNotNull(signer.signedAttributes.get(SMIMEAttributes.encrypKeyPref))
    }

    @Test
    fun verifiesOpaqueSignedData() {
        val opaque = rebuilt(Smime.signDetached(text, alice.p12, alice.password), content = text)
        val (content, verified) = Smime.verifyOpaque(opaque)

        assertArrayEquals(text, content)
        assertTrue(verified.valid)
        assertArrayEquals(alice.certDer, verified.signer?.der)
        assertTrue(Smime.verifyOpaque(base64(opaque)).second.valid)

        val (other, wrong) = Smime.verifyOpaque(rebuilt(opaque, content = garbage))
        assertArrayEquals(garbage, other)
        assertFalse(wrong.valid)
    }

    @Test
    fun whatIsNotSignedDataIsMalformed() {
        val signature = Smime.signDetached(text, alice.p12, alice.password)

        assertThrows(SmimeException.Malformed::class.java) { Smime.verifyDetached(text, garbage) }
        assertThrows(SmimeException.Malformed::class.java) { Smime.verifyDetached(text, signature.copyOf(signature.size / 2)) }
        assertThrows(SmimeException.Malformed::class.java) { Smime.verifyDetached(text, Smime.encrypt(text, listOf(alice.certDer))) }
        assertThrows(SmimeException.Malformed::class.java) { Smime.verifyOpaque(garbage) }
        assertThrows("a detached signature has no content", SmimeException.Malformed::class.java) { Smime.verifyOpaque(signature) }
    }

    @Test
    fun certsOnlyDataHasNoValidSignature() {
        val verified = Smime.verifyDetached(text, certsOnly(alice.certDer))

        assertFalse(verified.valid)
        assertNull(verified.signer)
        assertEquals(1, verified.certificates.size)
    }

    // ---- kind ----

    @Test
    fun tellsKindsApart() {
        val enveloped = Smime.encrypt(text, listOf(alice.certDer))
        val signature = Smime.signDetached(text, alice.p12, alice.password)
        val certs = certsOnly(alice.certDer, all.caDer)

        assertEquals(SmimeKind.ENVELOPED, Smime.kind(enveloped))
        assertEquals(SmimeKind.ENVELOPED, Smime.kind(base64(enveloped)))
        assertEquals(SmimeKind.ENVELOPED, Smime.kind(pem("PKCS7", enveloped).toByteArray()))
        assertEquals(SmimeKind.SIGNED, Smime.kind(signature))
        assertEquals(SmimeKind.SIGNED, Smime.kind(rebuilt(signature, content = text)))
        assertEquals(SmimeKind.SIGNED, Smime.kind(base64(signature)))
        assertEquals(SmimeKind.CERTS_ONLY, Smime.kind(certs))
        assertEquals(SmimeKind.CERTS_ONLY, Smime.kind(base64(certs)))
        for (other in listOf(garbage, ByteArray(0), alice.certDer, alice.p12, enveloped.copyOf(10), byteArrayOf(0x30))) {
            assertEquals(SmimeKind.UNKNOWN, Smime.kind(other))
        }
    }
}
