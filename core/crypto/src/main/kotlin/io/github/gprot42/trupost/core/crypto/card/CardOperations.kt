package io.github.gprot42.trupost.core.crypto.card

import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.bcpg.ECPublicBCPGKey
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.bcpg.RSAPublicBCPGKey
import org.bouncycastle.crypto.params.AsymmetricKeyParameter
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.params.X448PublicKeyParameters
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPKeyPair
import org.bouncycastle.openpgp.PGPPrivateKey
import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.operator.PGPContentSigner
import org.bouncycastle.openpgp.operator.PGPContentSignerBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyCryptoCallback
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyDataDecryptorFactory
import java.io.OutputStream
import java.math.BigInteger

/**
 * Opens a message's session key with the card instead of a secret key in memory. Bouncy Castle does everything
 * around it (key derivation, unwrapping, decrypting the message); only the private-key step goes to the card.
 */
internal class CardDecryption(private val key: PGPPublicKey, private val card: OpenPgpCard) :
    BcPublicKeyDataDecryptorFactory(PGPKeyPair(key, null)) {

    override fun getCryptoCallback(privKey: AsymmetricKeyParameter?): BcPublicKeyCryptoCallback = object : BcPublicKeyCryptoCallback() {
        /** RSA: the card takes a padding-indicator byte and the ciphertext at full modulus length, returns the session data. */
        override fun decrypt(algorithm: Int, encrypted: Array<ByteArray>): ByteArray {
            val rsa = key.publicKeyPacket.key as? RSAPublicBCPGKey ?: throw PGPException("not an RSA key")
            val size = (rsa.modulus.bitLength() + 7) / 8
            val ciphertext = encrypted[0]
            if (ciphertext.size > size) throw PGPException("ciphertext longer than the key")
            return card.decipher(byteArrayOf(0) + ByteArray(size - ciphertext.size) + ciphertext)
        }

        /** ECDH: the card takes the sender's one-time public point and returns the shared secret. */
        override fun decrypt(algorithm: Int, peer: AsymmetricKeyParameter): ByteArray {
            val point = when (peer) {
                is X25519PublicKeyParameters -> peer.encoded
                is X448PublicKeyParameters -> peer.encoded
                is ECPublicKeyParameters -> peer.q.getEncoded(false)
                else -> throw PGPException("unsupported key type for a security key")
            }
            val request = Tlv.encode(0xA6, Tlv.encode(0x7F49, Tlv.encode(0x86, point)))
            return sharedSecret(card.decipher(request), peer)
        }
    }

    /**
     * Cards answer in different shapes: the bare secret, the X25519 secret with GnuPG's 0x40 prefix, or a whole
     * uncompressed point. Bouncy Castle wants the bare secret (the x-coordinate for NIST curves).
     */
    private fun sharedSecret(answer: ByteArray, peer: AsymmetricKeyParameter): ByteArray {
        val native = when (peer) {
            is X25519PublicKeyParameters -> X25519_SIZE
            is X448PublicKeyParameters -> X448_SIZE
            else -> null
        }
        if (native != null) {
            return if (answer.size == native + 1 && answer[0] == PREFIX_NATIVE) answer.copyOfRange(1, answer.size) else answer
        }
        val size = ((peer as ECPublicKeyParameters).parameters.curve.fieldSize + 7) / 8
        return when {
            answer.size == 2 * size + 1 && answer[0] == PREFIX_UNCOMPRESSED -> answer.copyOfRange(1, 1 + size)
            answer.size == size + 1 && answer[0] == PREFIX_NATIVE -> answer.copyOfRange(1, answer.size)
            else -> answer
        }
    }

    private companion object {
        const val X25519_SIZE = 32
        const val X448_SIZE = 56
        const val PREFIX_NATIVE: Byte = 0x40
        const val PREFIX_UNCOMPRESSED: Byte = 0x04
    }
}

/**
 * Signs with the card: Bouncy Castle hashes the data, the card signs the hash. The hash is chosen to suit the key
 * (OpenPGP cards sign a hash no longer than an ECDSA key allows).
 */
internal class CardSigning(private val key: PGPPublicKey, private val card: OpenPgpCard) : PGPContentSignerBuilder {
    val hashAlgorithm: Int = when (key.algorithm) {
        PublicKeyAlgorithmTags.ECDSA -> when ((key.publicKeyPacket.key as ECPublicBCPGKey).encodedPoint.bitLength()) {
            in 0..P256_POINT_BITS -> HashAlgorithmTags.SHA256
            in 0..P384_POINT_BITS -> HashAlgorithmTags.SHA384
            else -> HashAlgorithmTags.SHA512
        }
        else -> HashAlgorithmTags.SHA512
    }

    /** The private-key stand-in Bouncy Castle's signature generator expects; it holds no secret. */
    fun placeholder(): PGPPrivateKey = PGPPrivateKey(key.keyID, key.publicKeyPacket, null)

    override fun build(signatureType: Int, privateKey: PGPPrivateKey?): PGPContentSigner {
        val digest = BcPGPDigestCalculatorProvider().get(hashAlgorithm)
        return object : PGPContentSigner {
            private var hash: ByteArray? = null

            override fun getOutputStream(): OutputStream = digest.outputStream
            override fun getDigest(): ByteArray = hash ?: digest.digest.also { hash = it }
            override fun getSignature(): ByteArray = signatureFromCard(getDigest())
            override fun getType() = signatureType
            override fun getHashAlgorithm() = this@CardSigning.hashAlgorithm
            override fun getKeyAlgorithm() = key.algorithm
            override fun getKeyID() = key.keyID
        }
    }

    /** What the card is asked to sign, and its answer put in the form Bouncy Castle expects for the algorithm. */
    private fun signatureFromCard(hash: ByteArray): ByteArray = when (key.algorithm) {
        PublicKeyAlgorithmTags.RSA_GENERAL, PublicKeyAlgorithmTags.RSA_SIGN -> card.sign(digestInfo(hash))
        // Raw r and s, each half the answer, become the DER sequence the generator unpacks.
        PublicKeyAlgorithmTags.ECDSA -> {
            val raw = card.sign(hash)
            val half = raw.size / 2
            DERSequence(arrayOf(ASN1Integer(BigInteger(1, raw.copyOfRange(0, half))), ASN1Integer(BigInteger(1, raw.copyOfRange(half, raw.size)))))
                .encoded
        }
        // EdDSA: the card signs the hash. The legacy form (v4 keys) splits the answer into R and S; Ed25519 and
        // Ed448 (RFC 9580) keep it whole.
        PublicKeyAlgorithmTags.EDDSA_LEGACY, PublicKeyAlgorithmTags.Ed25519, PublicKeyAlgorithmTags.Ed448 -> card.sign(hash)
        else -> throw PGPException("a security key can't sign with algorithm ${key.algorithm}")
    }

    /** RSA signs a DigestInfo: the hash with an ASN.1 header naming the algorithm. */
    private fun digestInfo(hash: ByteArray): ByteArray {
        val prefix = when (hashAlgorithm) {
            HashAlgorithmTags.SHA256 -> SHA256_PREFIX
            HashAlgorithmTags.SHA384 -> SHA384_PREFIX
            else -> SHA512_PREFIX
        }
        return prefix.chunked(2).map { it.toInt(16).toByte() }.toByteArray() + hash
    }

    private companion object {
        /** An uncompressed point is 0x04 and two coordinates: about 2 × curve bits + 3. */
        const val P256_POINT_BITS = 2 * 256 + 8
        const val P384_POINT_BITS = 2 * 384 + 8
        const val SHA256_PREFIX = "3031300d060960864801650304020105000420"
        const val SHA384_PREFIX = "3041300d060960864801650304020205000430"
        const val SHA512_PREFIX = "3051300d060960864801650304020305000440"
    }
}
