package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.bcpg.CompressionAlgorithmTags
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPCompressedData
import org.bouncycastle.openpgp.PGPCompressedDataGenerator
import org.bouncycastle.openpgp.PGPEncryptedDataGenerator
import org.bouncycastle.openpgp.PGPEncryptedDataList
import org.bouncycastle.openpgp.PGPKeyPair
import org.bouncycastle.openpgp.PGPLiteralData
import org.bouncycastle.openpgp.PGPLiteralDataGenerator
import org.bouncycastle.openpgp.PGPObjectFactory
import org.bouncycastle.openpgp.PGPPublicKeyEncryptedData
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureGenerator
import org.bouncycastle.openpgp.PGPSignatureList
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPContentVerifierBuilderProvider
import org.bouncycastle.openpgp.operator.bc.BcPGPDataEncryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyDataDecryptorFactory
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyKeyEncryptionMethodGenerator
import org.bouncycastle.openpgp.operator.PublicKeyDataDecryptorFactory
import io.github.gprot42.trupost.core.crypto.card.CardDecryption
import io.github.gprot42.trupost.core.crypto.card.CardException
import io.github.gprot42.trupost.core.crypto.card.CardKey
import io.github.gprot42.trupost.core.crypto.card.CardSigning
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.Date

/** One way to try opening a message: a part of it, and what would open that part. */
private typealias Attempt = Pair<PGPPublicKeyEncryptedData, () -> PublicKeyDataDecryptorFactory>

/** Writing and reading encrypted messages. */
internal object PgpMessages {
    private const val BUFFER = 1 shl 16

    // ---- writing ----

    /** AES-256 with integrity protection, compressed; signed inside the encryption when a signer is given. */
    fun encrypt(plain: ByteArray, recipients: List<PGPPublicKeyRing>, signer: PGPSecretKeyRing?): ByteArray =
        encryptWith(plain, recipients) { signer?.let(::signatureGenerator) }

    /** Signed by the key on a security key: the card computes the signature. */
    fun encryptSignedByCard(plain: ByteArray, recipients: List<PGPPublicKeyRing>, card: CardKey): ByteArray =
        encryptWith(plain, recipients) { cardSignatureGenerator(card) }

    private fun encryptWith(plain: ByteArray, recipients: List<PGPPublicKeyRing>, makeSigner: () -> PGPSignatureGenerator?): ByteArray {
        if (recipients.isEmpty()) throw PgpException.UnusableKey("No recipient keys")
        val encryptor = PGPEncryptedDataGenerator(
            BcPGPDataEncryptorBuilder(SymmetricKeyAlgorithmTags.AES_256).setWithIntegrityPacket(true).setSecureRandom(SecureRandom()),
        )
        for (ring in recipients) {
            val key = PgpKeys.encryptionKey(ring)
                ?: throw PgpException.UnusableKey("Key ${PgpKeys.fingerprint(ring.publicKey)} has no usable encryption key")
            encryptor.addMethod(BcPublicKeyKeyEncryptionMethodGenerator(key))
        }
        val signature = makeSigner()
        return failingAs(PgpException::UnusableKey, "Couldn't encrypt with these keys") {
            PgpArmor.write { armor ->
                encryptor.open(armor, ByteArray(BUFFER)).use { encrypted ->
                    PGPCompressedDataGenerator(CompressionAlgorithmTags.ZLIB).open(encrypted).use { compressed ->
                        writeSigned(compressed, plain, signature)
                    }
                }
            }
        }
    }

    /** One-pass header, the data, then the signature: the layout GnuPG writes and verifies in one read. */
    private fun writeSigned(out: OutputStream, plain: ByteArray, signature: PGPSignatureGenerator?) {
        signature?.generateOnePassVersion(false)?.encode(out)
        PGPLiteralDataGenerator().open(out, PGPLiteralData.BINARY, "", plain.size.toLong(), Date()).use { it.write(plain) }
        if (signature != null) {
            signature.update(plain)
            signature.generate().encode(out)
        }
    }

    private fun signatureGenerator(ring: PGPSecretKeyRing): PGPSignatureGenerator {
        val key = PgpKeys.signingKey(ring) ?: throw PgpException.UnusableKey("The signing key can't sign")
        if (PgpSecretKeys.isLocked(key)) throw PgpException.UnusableKey("The signing key is locked with a passphrase")
        return failingAs(PgpException::UnusableKey, "The signing key is unusable") {
            val signer = BcPGPContentSignerBuilder(key.publicKey.algorithm, HashAlgorithmTags.SHA512)
            PGPSignatureGenerator(signer, key.publicKey).apply { init(PGPSignature.BINARY_DOCUMENT, key.extractPrivateKey(null)) }
        }
    }

    private fun cardSignatureGenerator(card: CardKey): PGPSignatureGenerator {
        val key = PgpKeys.cardSigningKey(card.ring, card.info) ?: throw PgpException.UnusableKey("The security key's signing key isn't in this certificate")
        val signing = CardSigning(key, card.card)
        return PGPSignatureGenerator(signing, key).apply { init(PGPSignature.BINARY_DOCUMENT, signing.placeholder()) }
    }

    // ---- reading ----

    fun decrypt(data: ByteArray, secrets: List<PGPSecretKeyRing>, verifiers: List<PGPPublicKeyRing>, card: CardKey? = null): PgpDecrypted {
        val sessions = failingAs(PgpException::Malformed, "Not an OpenPGP message") { sessions(data) }
        // A wildcard id means the sender hid the recipient: every key of ours is worth a try.
        val attempts = sessions.flatMap { session ->
            val id = session.keyIdentifier
            val keys = if (id.isWildcard) secrets.flatMap { it.secretKeys.asSequence() } else secrets.mapNotNull { it.getSecretKey(id) }
            keys.filterNot { it.isPrivateKeyEmpty }.map { key -> session to { decryptorFor(key) } }
        } + cardAttempts(sessions, card)
        if (attempts.isEmpty()) throw PgpException.NoMatchingKey(sessions.map { PgpArmor.keyIdHex(it.keyIdentifier.keyId) })

        var failure: PgpException? = null
        for ((session, decryptor) in attempts) {
            try {
                return open(session, decryptor, verifiers)
            } catch (e: PgpException) {
                failure = e
            }
        }
        throw failure ?: PgpException.Malformed("Couldn't decrypt")
    }

    /** The key IDs a message was encrypted to (0 for a hidden recipient). */
    fun recipients(data: ByteArray): List<Long> =
        failingAs(PgpException::Malformed, "Not an OpenPGP message") { sessions(data) }.map { it.keyIdentifier.keyId }

    /** The card's decryption key is used only for the part encrypted to it, or a hidden recipient. */
    private fun cardAttempts(sessions: List<PGPPublicKeyEncryptedData>, card: CardKey?): List<Attempt> {
        card ?: return emptyList()
        val key = PgpKeys.cardDecryptionKey(card.ring, card.info) ?: return emptyList()
        return sessions.filter { it.keyIdentifier.isWildcard || it.keyIdentifier.keyId == key.keyID }
            .map { session -> session to { CardDecryption(key, card.card) } }
    }

    private fun decryptorFor(key: PGPSecretKey): PublicKeyDataDecryptorFactory {
        if (PgpSecretKeys.isLocked(key)) throw PgpException.UnusableKey("The secret key is locked with a passphrase")
        return BcPublicKeyDataDecryptorFactory(PGPKeyPair(key.publicKey, key.extractPrivateKey(null)))
    }

    /** The public-key encrypted parts of the message; armored text may sit inside a longer mail body. */
    private fun sessions(data: ByteArray): List<PGPPublicKeyEncryptedData> {
        val block = PgpArmor.blocks(String(data, Charsets.ISO_8859_1), PgpArmor.MESSAGE).firstOrNull()
        val bytes = block?.toByteArray(Charsets.ISO_8859_1) ?: data
        val factory = PGPObjectFactory(PGPUtil.getDecoderStream(ByteArrayInputStream(bytes)), PgpKeys.fingerprints)
        val list = generateSequence { factory.nextObject() }.filterIsInstance<PGPEncryptedDataList>().firstOrNull()
            ?: throw PgpException.Malformed("Not an encrypted OpenPGP message")
        return list.filterIsInstance<PGPPublicKeyEncryptedData>()
    }

    /**
     * The whole plaintext is read and the integrity check passed before anything is returned, so a caller can
     * never see bytes from a message somebody altered.
     */
    private fun open(session: PGPPublicKeyEncryptedData, decryptor: () -> PublicKeyDataDecryptorFactory, verifiers: List<PGPPublicKeyRing>): PgpDecrypted {
        // Two protected kinds exist: the classic one with a hash at the end, and the AEAD packets newer GnuPG writes.
        if (!session.isIntegrityProtected && !session.isAEAD) throw PgpException.Malformed("The message has no integrity protection")
        val factory = failingAs(PgpException::UnusableKey, "The secret key is unusable") { decryptor() }
        val content = failingAs(PgpException::Malformed, "The message is corrupt") { checkedContent(session, factory) }
        return PgpDecrypted(content.plain, signature(content, verifiers))
    }

    private fun checkedContent(session: PGPPublicKeyEncryptedData, factory: PublicKeyDataDecryptorFactory): Content {
        val clear = session.getDataStream(factory)
        val content = read(clear)
        clear.readBytes()
        // AEAD packets authenticate each chunk as it is read; only the older kind has a final check to ask for.
        if (!session.isAEAD && !session.verify()) throw PgpException.Malformed("The message failed its integrity check")
        return content
    }

    private class Content(val plain: ByteArray, val signatures: List<PGPSignature>)

    private fun read(clear: InputStream): Content {
        var factory = PGPObjectFactory(clear, PgpKeys.fingerprints)
        var plain: ByteArray? = null
        val signatures = ArrayList<PGPSignature>()
        while (true) {
            when (val next = factory.nextObject() ?: break) {
                is PGPCompressedData -> factory = PGPObjectFactory(next.dataStream, PgpKeys.fingerprints)
                is PGPSignatureList -> signatures += next
                is PGPLiteralData -> {
                    // Two bodies in one message is a trick to show one text and sign another.
                    if (plain != null) throw PgpException.Malformed("The message has more than one body")
                    plain = next.inputStream.readBytes()
                }
            }
        }
        return Content(plain ?: throw PgpException.Malformed("The message has no body"), signatures)
    }

    /** Judged by the first signature whose key we have; the others are from people we can't check anyway. */
    private fun signature(content: Content, verifiers: List<PGPPublicKeyRing>): PgpSignature {
        val first = content.signatures.firstOrNull() ?: return PgpSignature.None
        for (signature in content.signatures) {
            val (ring, key) = PgpKeys.verificationKey(verifiers, signature.keyID) ?: continue
            val good = runCatching {
                signature.init(BcPGPContentVerifierBuilderProvider(), key)
                signature.update(content.plain)
                isDocumentSignature(signature) && signature.verify()
            }.getOrDefault(false)
            if (!good) return PgpSignature.Bad
            return PgpSignature.Good(PgpKeys.fingerprint(ring.publicKey), PgpKeys.userIds(ring.publicKey).firstOrNull())
        }
        return PgpSignature.UnknownKey(PgpArmor.keyIdHex(first.keyID))
    }

    private fun isDocumentSignature(signature: PGPSignature): Boolean =
        signature.signatureType == PGPSignature.BINARY_DOCUMENT || signature.signatureType == PGPSignature.CANONICAL_TEXT_DOCUMENT

    /** Bouncy Castle wraps what the card's callback throws; the card's own complaint is the useful one. */
    private fun cardFailure(e: Throwable): CardException? =
        generateSequence(e) { it.cause }.take(MAX_CAUSES).filterIsInstance<CardException>().firstOrNull()

    private const val MAX_CAUSES = 8

    /** Bouncy Castle reports bad input with checked, runtime and even index errors; callers get one of ours. */
    @Suppress("TooGenericExceptionCaught")
    private inline fun <T> failingAs(failure: (String, Throwable?) -> PgpException, message: String, block: () -> T): T =
        try {
            block()
        } catch (e: PgpException) {
            throw e
        } catch (e: CardException) {
            // Wrong PIN, key removed too soon: the caller tells the person, so these pass through as they are.
            throw e
        } catch (e: Exception) {
            cardFailure(e)?.let { throw it }
            throw failure(message, e)
        }
}
