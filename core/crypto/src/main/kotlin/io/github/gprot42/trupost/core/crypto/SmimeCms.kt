package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.cms.AttributeTable
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers
import org.bouncycastle.asn1.cms.ContentInfo
import org.bouncycastle.asn1.cms.GCMParameters
import org.bouncycastle.asn1.cms.IssuerAndSerialNumber
import org.bouncycastle.asn1.cms.SignedData
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.pkcs.RSAESOAEPparams
import org.bouncycastle.asn1.smime.SMIMECapabilitiesAttribute
import org.bouncycastle.asn1.smime.SMIMECapabilityVector
import org.bouncycastle.asn1.smime.SMIMEEncryptionKeyPreferenceAttribute
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cms.CMSAlgorithm
import org.bouncycastle.cms.CMSAuthEnvelopedData
import org.bouncycastle.cms.CMSEnvelopedData
import org.bouncycastle.cms.CMSEnvelopedDataGenerator
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.DefaultCMSSignatureAlgorithmNameGenerator
import org.bouncycastle.cms.DefaultSignedAttributeTableGenerator
import org.bouncycastle.cms.KeyAgreeRecipientInformation
import org.bouncycastle.cms.KeyTransRecipientInformation
import org.bouncycastle.cms.Recipient
import org.bouncycastle.cms.RecipientInfoGenerator
import org.bouncycastle.cms.RecipientInformation
import org.bouncycastle.cms.RecipientInformationStore
import org.bouncycastle.cms.RecipientOperator
import org.bouncycastle.cms.SignerInfoGeneratorBuilder
import org.bouncycastle.cms.SignerInformation
import org.bouncycastle.cms.SignerInformationVerifier
import org.bouncycastle.cms.bc.BcCMSContentEncryptorBuilder
import org.bouncycastle.cms.bc.BcRSAKeyTransEnvelopedRecipient
import org.bouncycastle.cms.bc.BcRSAKeyTransRecipientInfoGenerator
import org.bouncycastle.cms.jcajce.JceKeyAgreeAuthEnvelopedRecipient
import org.bouncycastle.cms.jcajce.JceKeyAgreeEnvelopedRecipient
import org.bouncycastle.cms.jcajce.JceKeyAgreeRecipientInfoGenerator
import org.bouncycastle.crypto.CipherParameters
import org.bouncycastle.crypto.encodings.OAEPEncoding
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.engines.RSABlindedEngine
import org.bouncycastle.crypto.io.CipherInputStream
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.AsymmetricKeyParameter
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.RSAKeyParameters
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.DefaultDigestAlgorithmIdentifierFinder
import org.bouncycastle.operator.DefaultSignatureAlgorithmIdentifierFinder
import org.bouncycastle.operator.InputAEADDecryptor
import org.bouncycastle.operator.bc.BcDefaultDigestProvider
import org.bouncycastle.operator.bc.BcDigestCalculatorProvider
import org.bouncycastle.operator.bc.BcECContentSignerBuilder
import org.bouncycastle.operator.bc.BcRSAContentSignerBuilder
import org.bouncycastle.util.CollectionStore
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.PKCS8EncodedKeySpec

/** CMS (RFC 5652) as S/MIME uses it: EnvelopedData, AuthEnvelopedData and SignedData. */
internal object SmimeCms {
    private val signatureAlgorithms = DefaultSignatureAlgorithmIdentifierFinder()
    private val digestAlgorithms = DefaultDigestAlgorithmIdentifierFinder()

    /** Runs [block], turning whatever Bouncy Castle throws on input it can't process into [SmimeException.Malformed]. */
    @Suppress("TooGenericExceptionCaught") // Bouncy Castle throws all kinds of runtime exceptions on corrupt input
    fun <T> guarded(what: String, block: () -> T): T = try {
        block()
    } catch (e: SmimeException) {
        throw e
    } catch (e: Exception) {
        throw SmimeException.Malformed(what, e)
    }

    fun kind(data: ByteArray): SmimeKind {
        val info = SmimeDer.contentInfo(data)
        return when (info?.contentType) {
            CMSObjectIdentifiers.envelopedData, CMSObjectIdentifiers.authEnvelopedData -> SmimeKind.ENVELOPED
            CMSObjectIdentifiers.signedData -> when (SmimeCerts.orNull { SignedData.getInstance(info.content).signerInfos.size() }) {
                null -> SmimeKind.UNKNOWN
                0 -> SmimeKind.CERTS_ONLY
                else -> SmimeKind.SIGNED
            }
            else -> SmimeKind.UNKNOWN
        }
    }

    fun encrypt(content: ByteArray, recipients: List<X509CertificateHolder>): ByteArray {
        if (recipients.isEmpty()) throw SmimeException.UnusableCertificate("No recipient certificates")
        val generator = CMSEnvelopedDataGenerator()
        for (recipient in recipients) {
            if (!SmimeCerts.info(recipient).canEncrypt) {
                throw SmimeException.UnusableCertificate("The certificate of ${recipient.subject} can't be used for encryption")
            }
            generator.addRecipientInfoGenerator(guarded("Unusable recipient certificate") { recipientInfo(recipient) })
        }
        return guarded("Encryption failed") {
            val enveloped = generator.generate(CMSProcessableByteArray(content), BcCMSContentEncryptorBuilder(CMSAlgorithm.AES256_CBC).build())
            enveloped.toASN1Structure().getEncoded(ASN1Encoding.DER)
        }
    }

    // RSA with PKCS#1 v1.5 padding rather than OAEP: every S/MIME client reads it, and several still can't read OAEP.
    private fun recipientInfo(recipient: X509CertificateHolder): RecipientInfoGenerator =
        if (recipient.subjectPublicKeyInfo.algorithm.algorithm == X9ObjectIdentifiers.id_ecPublicKey) {
            SmimeEc.recipientInfo(recipient)
        } else {
            BcRSAKeyTransRecipientInfoGenerator(recipient)
        }

    fun decrypt(data: ByteArray, identity: SmimeIdentity): ByteArray {
        val info = SmimeDer.contentInfo(data) ?: throw SmimeException.Malformed("Not CMS data")
        return guarded("Unreadable encrypted data") {
            val authenticated = info.contentType == CMSObjectIdentifiers.authEnvelopedData
            val ours = recipients(info).recipients.firstOrNull { it.rid.match(identity.certificate) } ?: throw SmimeException.NoMatchingKey()
            ours.getContent(recipient(ours, identity, authenticated))
        }
    }

    private fun recipients(info: ContentInfo): RecipientInformationStore = when (info.contentType) {
        CMSObjectIdentifiers.authEnvelopedData -> CMSAuthEnvelopedData(info).recipientInfos
        CMSObjectIdentifiers.envelopedData -> CMSEnvelopedData(info).recipientInfos
        else -> throw SmimeException.Malformed("Not encrypted CMS data")
    }

    private fun recipient(ours: RecipientInformation, identity: SmimeIdentity, authenticated: Boolean): Recipient = when {
        ours is KeyTransRecipientInformation && identity.key is RSAKeyParameters -> RsaRecipient(identity.key)
        ours is KeyAgreeRecipientInformation && identity.key is ECPrivateKeyParameters -> SmimeEc.recipient(identity, authenticated)
        // Addressed to our certificate, but in a way its kind of key can't answer.
        else -> throw SmimeException.NoMatchingKey()
    }

    fun sign(content: ByteArray, identity: SmimeIdentity): ByteArray = guarded("Signing failed") {
        val rsa = identity.key is RSAKeyParameters
        val signatureAlgorithm = signatureAlgorithms.find(if (rsa) "SHA256withRSA" else "SHA256withECDSA")
        val digestAlgorithm = digestAlgorithms.find(signatureAlgorithm)
        val signer = if (rsa) {
            BcRSAContentSignerBuilder(signatureAlgorithm, digestAlgorithm).build(identity.key)
        } else {
            BcECContentSignerBuilder(signatureAlgorithm, digestAlgorithm).build(identity.key)
        }
        // Content type, message digest and signing time are added by the default generator.
        val attributes = DefaultSignedAttributeTableGenerator(AttributeTable(signedAttributes(identity.certificate)))
        val generator = CMSSignedDataGenerator()
        generator.addSignerInfoGenerator(
            SignerInfoGeneratorBuilder(BcDigestCalculatorProvider()).setSignedAttributeGenerator(attributes).build(signer, identity.certificate),
        )
        generator.addCertificates(CollectionStore(listOf(identity.certificate) + identity.chain))
        generator.generate(CMSProcessableByteArray(content), false).toASN1Structure().getEncoded(ASN1Encoding.DER)
    }

    /** Tells the recipient's mail program what we can read, and which certificate to encrypt replies to. */
    private fun signedAttributes(certificate: X509CertificateHolder): ASN1EncodableVector {
        val capabilities = SMIMECapabilityVector()
        listOf(
            NISTObjectIdentifiers.id_aes256_GCM, NISTObjectIdentifiers.id_aes256_CBC,
            NISTObjectIdentifiers.id_aes128_GCM, NISTObjectIdentifiers.id_aes128_CBC,
        ).forEach(capabilities::addCapability)
        val attributes = ASN1EncodableVector()
        attributes.add(SMIMECapabilitiesAttribute(capabilities))
        if (SmimeCerts.info(certificate).canEncrypt) {
            attributes.add(SMIMEEncryptionKeyPreferenceAttribute(IssuerAndSerialNumber(certificate.toASN1Structure())))
        }
        return attributes
    }

    fun verifyDetached(content: ByteArray, signature: ByteArray): SmimeVerified = guarded("Unreadable signature") {
        verify(CMSSignedData(CMSProcessableByteArray(content), signedData(signature)))
    }

    fun verifyOpaque(data: ByteArray): Pair<ByteArray, SmimeVerified> = guarded("Unreadable signed data") {
        val signed = CMSSignedData(signedData(data))
        val content = signed.signedContent?.content as? ByteArray ?: throw SmimeException.Malformed("The signed data carries no content")
        content to verify(signed)
    }

    private fun signedData(data: ByteArray): ContentInfo =
        SmimeDer.contentInfo(data)?.takeIf { it.contentType == CMSObjectIdentifiers.signedData } ?: throw SmimeException.Malformed("Not CMS signed data")

    /** Valid means every signer's signature checks out against a certificate carried in the message, and there is at least one. */
    private fun verify(signed: CMSSignedData): SmimeVerified {
        val carried = signed.certificates.getMatches(null).toList()
        val signers = signed.signerInfos.signers.toList()
        val signerCertificates = signers.map { signer -> carried.firstOrNull { signer.sid.match(it) } }
        val valid = signers.isNotEmpty() && signers.indices.all { i -> signerCertificates[i]?.let { verifies(signers[i], it) } == true }
        val first = signerCertificates.firstOrNull()
        return SmimeVerified(
            valid = valid,
            signer = first?.let(SmimeCerts::cert),
            certificates = (listOfNotNull(first) + carried.filter { it != first }).map(SmimeCerts::cert),
        )
    }

    // Checked against the bare public key: given the whole certificate, Bouncy Castle would also refuse a signing time
    // outside the certificate's validity, and whether the certificate was acceptable is for the caller to judge.
    private fun verifies(signer: SignerInformation, certificate: X509CertificateHolder): Boolean {
        val provider = SmimeCerts.verifierProvider(certificate.subjectPublicKeyInfo) ?: return false
        val names = DefaultCMSSignatureAlgorithmNameGenerator()
        val verifier = SignerInformationVerifier(names, signatureAlgorithms, provider, BcDigestCalculatorProvider())
        return SmimeCerts.orNull { signer.verify(verifier) } == true
    }
}

/**
 * Unwraps the content key with our RSA key. Bouncy Castle's lightweight recipient only knows PKCS#1 v1.5 padding and
 * CBC content; this adds RSA-OAEP key transport and AES-GCM content (AuthEnvelopedData), which newer senders use.
 */
private class RsaRecipient(private val key: AsymmetricKeyParameter) : BcRSAKeyTransEnvelopedRecipient(key) {
    override fun extractSecretKey(
        keyEncryptionAlgorithm: AlgorithmIdentifier,
        contentEncryptionAlgorithm: AlgorithmIdentifier,
        encryptedContentEncryptionKey: ByteArray,
    ): CipherParameters {
        if (keyEncryptionAlgorithm.algorithm != PKCSObjectIdentifiers.id_RSAES_OAEP) {
            return super.extractSecretKey(keyEncryptionAlgorithm, contentEncryptionAlgorithm, encryptedContentEncryptionKey)
        }
        val parameters = RSAESOAEPparams.getInstance(keyEncryptionAlgorithm.parameters) ?: RSAESOAEPparams()
        val digests = BcDefaultDigestProvider.INSTANCE
        val cipher = OAEPEncoding(
            RSABlindedEngine(),
            digests.get(parameters.hashAlgorithm),
            digests.get(AlgorithmIdentifier.getInstance(parameters.maskGenAlgorithm.parameters)),
            ASN1OctetString.getInstance(parameters.pSourceAlgorithm.parameters).octets,
        )
        cipher.init(false, key)
        return KeyParameter(cipher.processBlock(encryptedContentEncryptionKey, 0, encryptedContentEncryptionKey.size))
    }

    override fun getRecipientOperator(
        keyEncryptionAlgorithm: AlgorithmIdentifier,
        contentEncryptionAlgorithm: AlgorithmIdentifier,
        encryptedContentEncryptionKey: ByteArray,
    ): RecipientOperator {
        if (contentEncryptionAlgorithm.algorithm !in gcm) {
            return super.getRecipientOperator(keyEncryptionAlgorithm, contentEncryptionAlgorithm, encryptedContentEncryptionKey)
        }
        val contentKey = extractSecretKey(keyEncryptionAlgorithm, contentEncryptionAlgorithm, encryptedContentEncryptionKey) as KeyParameter
        return RecipientOperator(GcmDecryptor(contentEncryptionAlgorithm, contentKey))
    }

    private companion object {
        val gcm: Set<ASN1ObjectIdentifier> =
            setOf(NISTObjectIdentifiers.id_aes128_GCM, NISTObjectIdentifiers.id_aes192_GCM, NISTObjectIdentifiers.id_aes256_GCM)
    }
}

/** AES-GCM for AuthEnvelopedData (RFC 5083/5084). The stream fails at its end if the tag doesn't match. */
private class GcmDecryptor(private val algorithm: AlgorithmIdentifier, key: KeyParameter) : InputAEADDecryptor {
    private val cipher = GCMBlockCipher.newInstance(AESEngine.newInstance()).also {
        val parameters = GCMParameters.getInstance(algorithm.parameters)
        it.init(false, AEADParameters(key, parameters.icvLen * 8, parameters.nonce))
    }

    override fun getAlgorithmIdentifier(): AlgorithmIdentifier = algorithm

    override fun getInputStream(input: InputStream): InputStream = CipherInputStream(input, cipher)

    override fun getAADStream(): OutputStream = object : OutputStream() {
        override fun write(b: Int) = cipher.processAADByte(b.toByte())

        override fun write(b: ByteArray, off: Int, len: Int) = cipher.processAADBytes(b, off, len)
    }

    override fun getMAC(): ByteArray = cipher.mac
}

/**
 * EC keys encrypt by key agreement (ephemeral-static ECDH, RFC 5753), for which Bouncy Castle has no lightweight
 * operators. These go through JCA with our own provider instance, never the platform's provider of the same name.
 */
internal object SmimeEc {
    private val provider by lazy { BouncyCastleProvider() }

    fun recipientInfo(recipient: X509CertificateHolder): RecipientInfoGenerator {
        val certificate = JcaX509CertificateConverter().setProvider(provider).getCertificate(recipient)
        val ephemeral = KeyPairGenerator.getInstance("EC", provider).apply { initialize((certificate.publicKey as ECPublicKey).params) }.generateKeyPair()
        return JceKeyAgreeRecipientInfoGenerator(CMSAlgorithm.ECDH_SHA256KDF, ephemeral.private, ephemeral.public, CMSAlgorithm.AES256_WRAP)
            .setProvider(provider)
            .addRecipient(certificate)
    }

    fun recipient(identity: SmimeIdentity, authenticated: Boolean): Recipient {
        val key = KeyFactory.getInstance("EC", provider).generatePrivate(PKCS8EncodedKeySpec(identity.privateKeyInfo.encoded))
        return if (authenticated) JceKeyAgreeAuthEnvelopedRecipient(key).setProvider(provider) else JceKeyAgreeEnvelopedRecipient(key).setProvider(provider)
    }
}
