package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.asn1.ASN1IA5String
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers
import org.bouncycastle.asn1.cms.ContentInfo
import org.bouncycastle.asn1.edec.EdECObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x500.style.IETFUtils
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.util.PublicKeyFactory
import org.bouncycastle.operator.ContentVerifierProvider
import org.bouncycastle.operator.DefaultDigestAlgorithmIdentifierFinder
import org.bouncycastle.operator.bc.BcECContentVerifierProviderBuilder
import org.bouncycastle.operator.bc.BcEdDSAContentVerifierProviderBuilder
import org.bouncycastle.operator.bc.BcRSAContentVerifierProviderBuilder
import org.bouncycastle.util.encoders.Hex
import java.util.Base64

/** Telling DER from its text forms. Mail parts arrive either way, depending on who decoded the transfer encoding. */
internal object SmimeDer {
    private val pem = Regex("-----BEGIN ([A-Z0-9 ]+)-----(.*?)-----END \\1-----", RegexOption.DOT_MATCHES_ALL)

    /** Label and decoded body of every PEM block in the text. */
    fun pemBlocks(data: ByteArray): List<Pair<String, ByteArray>> =
        pem.findAll(String(data, Charsets.ISO_8859_1)).mapNotNull { match ->
            decode(match.groupValues[2])?.let { match.groupValues[1] to it }
        }.toList()

    /** The DER (or BER) bytes of something given raw, as bare base64, or as the first PEM block. Null if it is none of those. */
    fun of(data: ByteArray): ByteArray? = when {
        looksLikeDer(data) -> data
        else -> pemBlocks(data).firstOrNull()?.second ?: decode(String(data, Charsets.ISO_8859_1))
    }

    /** The top-level CMS structure, or null when the data isn't CMS. */
    fun contentInfo(data: ByteArray): ContentInfo? = of(data)?.let { der -> SmimeCerts.orNull { ContentInfo.getInstance(der) } }

    // Every structure we read is an ASN.1 SEQUENCE, and base64 never produces that first byte by accident ("M…").
    private fun looksLikeDer(data: ByteArray) = data.isNotEmpty() && data[0] == 0x30.toByte()

    private fun decode(base64: String): ByteArray? = try {
        Base64.getMimeDecoder().decode(base64).takeIf(::looksLikeDer)
    } catch (ignored: IllegalArgumentException) {
        null
    }
}

/** Reading certificates with Bouncy Castle's own parser, so the answers are the same on every Android version. */
internal object SmimeCerts {
    private val digests = DefaultDigestAlgorithmIdentifierFinder()
    private val certificateLabels = setOf("CERTIFICATE", "X509 CERTIFICATE")

    /** Runs [block]; anything Bouncy Castle throws on input it can't read becomes null. */
    @Suppress("TooGenericExceptionCaught") // Bouncy Castle throws all kinds of runtime exceptions on corrupt input
    fun <T> orNull(block: () -> T): T? = try {
        block()
    } catch (ignored: Exception) {
        null
    }

    fun parse(der: ByteArray): X509CertificateHolder? = orNull { X509CertificateHolder(der) }

    fun cert(holder: X509CertificateHolder): SmimeCert = SmimeCert(info(holder), holder.encoded)

    /** Certificates from one DER certificate, PEM blocks, or the certificate set of a PKCS#7 SignedData, in file order. */
    fun readAll(data: ByteArray): List<X509CertificateHolder> {
        val blocks = SmimeDer.pemBlocks(data)
        if (blocks.isNotEmpty() && data.firstOrNull() != 0x30.toByte()) {
            return blocks.flatMap { (label, der) -> if (label in certificateLabels) listOfNotNull(parse(der)) else fromSignedData(der) }
        }
        val der = SmimeDer.of(data) ?: return emptyList()
        return parse(der)?.let(::listOf) ?: fromSignedData(der)
    }

    private fun fromSignedData(der: ByteArray): List<X509CertificateHolder> = orNull {
        val info = ContentInfo.getInstance(der)
        if (info.contentType == CMSObjectIdentifiers.signedData) CMSSignedData(info).certificates.getMatches(null).toList() else null
    }.orEmpty()

    fun info(holder: X509CertificateHolder): SmimeCertInfo {
        val usage = holder.extensions?.let { orNull { KeyUsage.fromExtensions(it) } }
        val key = holder.subjectPublicKeyInfo.algorithm.algorithm
        return SmimeCertInfo(
            subject = holder.subject.toString(),
            issuer = holder.issuer.toString(),
            emails = emails(holder),
            serialHex = holder.serialNumber.toString(16).uppercase(),
            notBeforeMillis = holder.notBefore.time,
            notAfterMillis = holder.notAfter.time,
            fingerprintSha256 = sha256Hex(holder.encoded),
            canEncrypt = when (key) {
                PKCSObjectIdentifiers.rsaEncryption -> usage == null || usage.hasUsages(KeyUsage.keyEncipherment)
                X9ObjectIdentifiers.id_ecPublicKey -> usage == null || usage.hasUsages(KeyUsage.keyAgreement)
                else -> false
            },
            canSign = usage == null || usage.hasUsages(KeyUsage.digitalSignature) || usage.hasUsages(KeyUsage.nonRepudiation),
            isCa = holder.extensions?.let { orNull { BasicConstraints.fromExtensions(it) } }?.isCA == true,
            selfSigned = holder.subject == holder.issuer && signedBy(holder, holder.subjectPublicKeyInfo),
        )
    }

    private fun emails(holder: X509CertificateHolder): List<String> {
        val alternative = holder.extensions?.let { orNull { GeneralNames.fromExtensions(it, Extension.subjectAlternativeName) } }
            ?.names.orEmpty()
            .filter { it.tagNo == GeneralName.rfc822Name }
            .mapNotNull { orNull { ASN1IA5String.getInstance(it.name).string } }
        val inName = holder.subject.getRDNs(BCStyle.EmailAddress).flatMap { rdn -> rdn.typesAndValues.map { IETFUtils.valueToString(it.value) } }
        return (alternative + inName).map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
    }

    fun sha256Hex(data: ByteArray): String {
        val digest = SHA256Digest()
        digest.update(data, 0, data.size)
        return Hex.toHexString(ByteArray(digest.digestSize).also { digest.doFinal(it, 0) }).uppercase()
    }

    /** What checks signatures made with this public key, or null for a kind of key we don't handle. */
    fun verifierProvider(key: SubjectPublicKeyInfo): ContentVerifierProvider? = orNull {
        val parameters = PublicKeyFactory.createKey(key)
        when (key.algorithm.algorithm) {
            in rsaKeys -> BcRSAContentVerifierProviderBuilder(digests).build(parameters)
            X9ObjectIdentifiers.id_ecPublicKey -> BcECContentVerifierProviderBuilder(digests).build(parameters)
            in edKeys -> BcEdDSAContentVerifierProviderBuilder().build(parameters)
            else -> null
        }
    }

    private val rsaKeys =
        setOf<ASN1ObjectIdentifier>(PKCSObjectIdentifiers.rsaEncryption, PKCSObjectIdentifiers.id_RSASSA_PSS)
    private val edKeys = setOf<ASN1ObjectIdentifier>(EdECObjectIdentifiers.id_Ed25519, EdECObjectIdentifiers.id_Ed448)

    private fun signedBy(holder: X509CertificateHolder, key: SubjectPublicKeyInfo): Boolean =
        verifierProvider(key)?.let { verifier -> orNull { holder.isSignatureValid(verifier) } } == true
}
