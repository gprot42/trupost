package io.github.gprot42.trupost.core.crypto

/**
 * S/MIME for mail: reading certificates and PKCS#12 identities, and CMS encryption and signatures. Bouncy Castle
 * does the work, through its lightweight API wherever it has one, because Android's built-in "BC" provider is a
 * stripped copy. Nothing here decides whether a certificate is trusted: the app checks chains against the system's
 * certificate authorities. Everything blocks; opening a PKCS#12 file takes a noticeable moment.
 */
object Smime {
    /**
     * The end-entity certificate (the one with a private key) in a PKCS#12 file.
     * Throws [SmimeException.WrongPassword] or [SmimeException.Malformed].
     */
    fun identity(pkcs12: ByteArray, password: CharArray): SmimeCert = SmimeCerts.cert(SmimeIdentities.read(pkcs12, password).certificate)

    /** Every certificate in the PKCS#12 file other than the identity's own (its CA chain, nearest issuer first), possibly empty. */
    fun identityChain(pkcs12: ByteArray, password: CharArray): List<SmimeCert> = SmimeIdentities.read(pkcs12, password).chain.map(SmimeCerts::cert)

    /** Certificates from DER, PEM (one or several), or a PKCS#7 "certs-only"/SignedData blob. Unreadable input gives an empty list. */
    fun readCertificates(data: ByteArray): List<SmimeCert> = SmimeCerts.readAll(data).mapNotNull { SmimeCerts.orNull { SmimeCerts.cert(it) } }

    /**
     * CMS EnvelopedData (DER) that each recipient can read: AES-256-CBC content, the key sent with RSA PKCS#1 v1.5
     * (or ECDH for an EC certificate). Throws [SmimeException.UnusableCertificate] for a certificate that is
     * unreadable or can't be encrypted to, and when there are no recipients.
     */
    fun encrypt(content: ByteArray, recipientCertificatesDer: List<ByteArray>): ByteArray {
        val recipients = recipientCertificatesDer.map { der ->
            SmimeCerts.readAll(der).singleOrNull() ?: throw SmimeException.UnusableCertificate("A recipient's certificate is unreadable")
        }
        return SmimeCms.encrypt(content, recipients)
    }

    /**
     * Opens EnvelopedData or AuthEnvelopedData (DER, base64 or PEM) with the identity's private key. Throws
     * [SmimeException.NoMatchingKey] when it was not encrypted to this identity's certificate.
     */
    fun decrypt(enveloped: ByteArray, pkcs12: ByteArray, password: CharArray): ByteArray =
        SmimeCms.decrypt(enveloped, SmimeIdentities.read(pkcs12, password))

    /**
     * Detached CMS SignedData (DER) over exactly [content], with SHA-256. Carries the signer's certificate and its
     * chain, the signing time and what we can decrypt (SMIMECapabilities).
     */
    fun signDetached(content: ByteArray, pkcs12: ByteArray, password: CharArray): ByteArray =
        SmimeCms.sign(content, SmimeIdentities.read(pkcs12, password))

    /** Checks a detached signature (DER, base64 or PEM) over exactly [content]. Throws [SmimeException.Malformed] if it isn't one. */
    fun verifyDetached(content: ByteArray, signature: ByteArray): SmimeVerified = SmimeCms.verifyDetached(content, signature)

    /** Opaque signed data (the content is inside the SignedData): the content, and the check. */
    fun verifyOpaque(signedData: ByteArray): Pair<ByteArray, SmimeVerified> = SmimeCms.verifyOpaque(signedData)

    /**
     * What a CMS blob is, so a caller can decide what to do with a "smime.p7m": ENVELOPED, SIGNED, CERTS_ONLY
     * (SignedData with no signers), or UNKNOWN. Accepts DER, base64 or PEM.
     */
    fun kind(data: ByteArray): SmimeKind = SmimeCms.kind(data)
}
