package io.github.gprot42.trupost.core.crypto

/** One X.509 certificate and what it says about itself. Nothing here says whether anyone should trust it. */
data class SmimeCertInfo(
    /** Distinguished name as text, in the order the certificate stores it, e.g. "C=DE,O=Example,CN=Alice". */
    val subject: String,
    val issuer: String,
    /** Lower-case addresses from the subjectAltName (rfc822Name) and from an emailAddress in the subject. */
    val emails: List<String>,
    /** Upper-case hex without leading zeros. */
    val serialHex: String,
    val notBeforeMillis: Long,
    val notAfterMillis: Long,
    /** SHA-256 of the DER certificate: upper-case hex, no separators. */
    val fingerprintSha256: String,
    /** An RSA or EC key whose keyUsage, if there is one, allows keyEncipherment (RSA) or keyAgreement (EC). */
    val canEncrypt: Boolean,
    /** No keyUsage, or one that allows digitalSignature or nonRepudiation. */
    val canSign: Boolean,
    val isCa: Boolean,
    /** Issued to itself and signed with its own key. */
    val selfSigned: Boolean,
)

class SmimeCert(val info: SmimeCertInfo, val der: ByteArray)

/**
 * Result of checking a signature: purely cryptographic. It says nothing about whether the signer's certificate
 * is trusted, was valid when the message was signed, or belongs to the sender; the caller decides that.
 */
class SmimeVerified(
    /** The signature matches the content and the signer certificate in the message. */
    val valid: Boolean,
    /** The certificate that made the signature, if it was included. */
    val signer: SmimeCert?,
    /** Every certificate carried in the SignedData: the signer first, then the rest. */
    val certificates: List<SmimeCert>,
)

/** What a CMS blob is. A SignedData without signers only carries certificates. */
enum class SmimeKind { ENVELOPED, SIGNED, CERTS_ONLY, UNKNOWN }

sealed class SmimeException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The password doesn't open the PKCS#12 file. */
    class WrongPassword : SmimeException("Wrong password")

    /** Not what it should be (PKCS#12, CMS), corrupt, or protected in a way we can't read. */
    class Malformed(message: String, cause: Throwable? = null) : SmimeException(message, cause)

    /** The enveloped data is not for this identity. */
    class NoMatchingKey : SmimeException("Not encrypted to this certificate")

    /** The certificate can't do what was asked, e.g. a recipient certificate that cannot be encrypted to. */
    class UnusableCertificate(message: String) : SmimeException(message)
}
