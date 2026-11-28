package io.github.gprot42.trupost.core.crypto.card

import org.bouncycastle.bcpg.ArmoredOutputStream
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.bcpg.sig.KeyFlags
import org.bouncycastle.crypto.agreement.ECDHBasicAgreement
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.encodings.PKCS1Encoding
import org.bouncycastle.crypto.engines.RSABlindedEngine
import org.bouncycastle.crypto.params.AsymmetricKeyParameter
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.RSAKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.crypto.signers.HMacDSAKCalculator
import org.bouncycastle.openpgp.PGPKeyPair
import org.bouncycastle.openpgp.PGPKeyRingGenerator
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureSubpacketGenerator
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider
import org.bouncycastle.openpgp.operator.bc.BcPGPKeyConverter
import org.bouncycastle.openpgp.operator.bc.BcPGPKeyPairGeneratorProvider
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.util.Date

/**
 * A pretend OpenPGP card for tests, holding real keys and speaking the card's command language: SELECT, GET DATA,
 * VERIFY, PSO with command chaining, and answers handed out [chunk] bytes at a time through GET RESPONSE.
 * It follows the parts of the specification a mail app uses, including that the signing PIN is good for one
 * signature only.
 */
class SoftCard(
    private val signing: PGPKeyPair,
    private val decryption: PGPKeyPair,
    private val pin: String = PIN,
    private val chunk: Int = 100,
    /** Answer ECDH with a whole point (as some cards do) rather than the bare secret. */
    private val answerWithPoint: Boolean = false,
    /** Leave the fingerprint slots empty, as for version 6 keys, whose fingerprints don't fit. */
    private val withFingerprints: Boolean = true,
) : CardTransport {
    var triesLeft = MAX_TRIES
        private set
    var commands = 0
        private set
    private var signVerified = false
    private var decryptVerified = false
    private val chained = ByteArrayOutputStream()
    private var pending = ByteArray(0)
    private val converter = BcPGPKeyConverter()

    override fun transceive(command: ByteArray): ByteArray {
        commands++
        val cla = command[0].toInt() and 0xFF
        val ins = command[1].toInt() and 0xFF
        val p1 = command[2].toInt() and 0xFF
        val p2 = command[3].toInt() and 0xFF
        val data = if (command.size > SHORT_HEADER) command.copyOfRange(SHORT_HEADER, SHORT_HEADER + (command[4].toInt() and 0xFF)) else ByteArray(0)
        return when (ins) {
            0xA4 -> ok()
            0xC0 -> answer(pending)
            0xCA -> if (p2 == 0x6E) answer(applicationData()) else status(0x6A88)
            0x47 -> if (p1 == 0x81) answer(publicKey(data)) else status(0x6982)
            0x20 -> verify(p2, data)
            0x2A -> {
                chained.write(data)
                if (cla and 0x10 != 0) return ok()
                val whole = chained.toByteArray().also { chained.reset() }
                pso(p1, p2, whole)
            }
            else -> status(0x6D00)
        }
    }

    private fun verify(which: Int, entered: ByteArray): ByteArray {
        if (triesLeft == 0) return status(0x6983)
        if (String(entered) != pin) {
            triesLeft--
            return status(if (triesLeft == 0) 0x6983 else 0x63C0 or triesLeft)
        }
        triesLeft = MAX_TRIES
        if (which == 0x81) signVerified = true else decryptVerified = true
        return ok()
    }

    private fun pso(p1: Int, p2: Int, data: ByteArray): ByteArray = when {
        p1 == 0x9E && p2 == 0x9A && signVerified -> {
            signVerified = false
            answer(sign(data))
        }
        p1 == 0x80 && p2 == 0x86 && decryptVerified -> answer(decipher(data))
        p1 == 0x9E || p1 == 0x80 -> status(0x6982)
        else -> status(0x6A86)
    }

    /** 7F49 with the slot's public key: 81 modulus (and 82 exponent) for RSA, 86 point for curves. */
    private fun publicKey(template: ByteArray): ByteArray {
        val pair = if ((template[0].toInt() and 0xFF) == 0xB6) signing else decryption
        val inner = when (val k = pair.publicKey.publicKeyPacket.key) {
            is org.bouncycastle.bcpg.RSAPublicBCPGKey -> SoftTlv.encode(0x81, unsigned(k.modulus.toByteArray())) + SoftTlv.encode(0x82, unsigned(k.publicExponent.toByteArray()))
            is org.bouncycastle.bcpg.ECPublicBCPGKey -> {
                val point = unsigned(k.encodedPoint.toByteArray())
                // Cards give Curve25519 points raw, without OpenPGP's 0x40 marker.
                SoftTlv.encode(0x86, if (point.size == 33 && point[0] == 0x40.toByte()) point.copyOfRange(1, 33) else point)
            }
            is org.bouncycastle.bcpg.OctetArrayBCPGKey -> SoftTlv.encode(0x86, k.key)
            else -> error("unsupported")
        }
        return SoftTlv.encode(0x7F49, inner)
    }

    private fun unsigned(b: ByteArray) = if (b.size > 1 && b[0] == 0.toByte()) b.copyOfRange(1, b.size) else b

    private fun sign(data: ByteArray): ByteArray = when (val key = private(signing)) {
        is RSAKeyParameters -> PKCS1Encoding(RSABlindedEngine()).apply { init(true, key) }.processBlock(data, 0, data.size)
        is Ed25519PrivateKeyParameters -> Ed25519Signer().run { init(true, key); update(data, 0, data.size); generateSignature() }
        is org.bouncycastle.crypto.params.Ed448PrivateKeyParameters ->
            org.bouncycastle.crypto.signers.Ed448Signer(ByteArray(0)).run { init(true, key); update(data, 0, data.size); generateSignature() }
        is ECPrivateKeyParameters -> {
            val (r, s) = ECDSASigner(HMacDSAKCalculator(SHA256Digest())).run { init(true, key); generateSignature(data) }.let { it[0] to it[1] }
            val size = (key.parameters.curve.fieldSize + 7) / 8
            fixed(r, size) + fixed(s, size)
        }
        else -> error("unsupported")
    }

    private fun decipher(data: ByteArray): ByteArray = when (val key = private(decryption)) {
        is RSAKeyParameters -> {
            check(data[0] == 0.toByte()) { "padding indicator" }
            PKCS1Encoding(RSABlindedEngine()).apply { init(false, key) }.processBlock(data, 1, data.size - 1)
        }
        is X25519PrivateKeyParameters -> {
            val point = SoftTlv.find(data, 0x86)!!
            ByteArray(32).also { X25519Agreement().apply { init(key) }.calculateAgreement(X25519PublicKeyParameters(point), it, 0) }
        }
        is org.bouncycastle.crypto.params.X448PrivateKeyParameters -> {
            val point = SoftTlv.find(data, 0x86)!!
            ByteArray(56).also {
                org.bouncycastle.crypto.agreement.X448Agreement().apply { init(key) }
                    .calculateAgreement(org.bouncycastle.crypto.params.X448PublicKeyParameters(point), it, 0)
            }
        }
        is ECPrivateKeyParameters -> {
            val point = key.parameters.curve.decodePoint(SoftTlv.find(data, 0x86)!!)
            if (answerWithPoint) {
                point.multiply(key.d).normalize().getEncoded(false)
            } else {
                val x = ECDHBasicAgreement().apply { init(key) }.calculateAgreement(ECPublicKeyParameters(point, key.parameters))
                fixed(x, (key.parameters.curve.fieldSize + 7) / 8)
            }
        }
        else -> error("unsupported")
    }

    private fun private(pair: PGPKeyPair): AsymmetricKeyParameter = converter.getPrivateKey(pair.privateKey)

    private fun applicationData(): ByteArray {
        val aid = byteArrayOf(0xD2.toByte(), 0x76, 0, 1, 0x24, 1, 3, 4, 0, 6, 0x12, 0x34, 0x56, 0x78, 0, 0)
        val fingerprints = if (withFingerprints) signing.publicKey.fingerprint + decryption.publicKey.fingerprint + ByteArray(20) else ByteArray(60)
        val discretionary = SoftTlv.encode(0xC1, byteArrayOf(cardAlgorithm(signing).toByte())) +
            SoftTlv.encode(0xC2, byteArrayOf(cardAlgorithm(decryption).toByte())) +
            SoftTlv.encode(0xC4, byteArrayOf(0, 127, 127, 127, triesLeft.toByte(), 0, 3)) +
            SoftTlv.encode(0xC5, fingerprints)
        return SoftTlv.encode(0x6E, SoftTlv.encode(0x4F, aid) + SoftTlv.encode(0x73, discretionary))
    }

    private fun cardAlgorithm(pair: PGPKeyPair) = when (pair.publicKey.algorithm) {
        PublicKeyAlgorithmTags.RSA_GENERAL -> 1
        PublicKeyAlgorithmTags.ECDH -> 18
        PublicKeyAlgorithmTags.ECDSA -> 19
        PublicKeyAlgorithmTags.X25519, PublicKeyAlgorithmTags.X448 -> 18
        else -> 22
    }

    /** Up to [chunk] bytes now; the rest waits for GET RESPONSE, as real cards do with long answers. */
    private fun answer(bytes: ByteArray): ByteArray {
        if (bytes.size <= chunk) {
            pending = ByteArray(0)
            return bytes + byteArrayOf(0x90.toByte(), 0)
        }
        pending = bytes.copyOfRange(chunk, bytes.size)
        return bytes.copyOfRange(0, chunk) + byteArrayOf(0x61, minOf(pending.size, 0xFF).toByte())
    }

    private fun ok() = byteArrayOf(0x90.toByte(), 0)

    private fun status(sw: Int) = byteArrayOf((sw shr 8).toByte(), sw.toByte())

    private fun fixed(n: BigInteger, size: Int): ByteArray {
        val raw = n.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return ByteArray(size - raw.size) + raw
    }

    companion object {
        const val PIN = "123456"
        const val MAX_TRIES = 3
        private const val SHORT_HEADER = 5

        /** A certificate made the way GnuPG makes one for a card: a signing primary key and an encryption subkey. */
        class Made(val publicArmored: String, val signing: PGPKeyPair, val decryption: PGPKeyPair, private val version: Int = 4) {
            fun card(chunk: Int = 100, answerWithPoint: Boolean = false) =
                SoftCard(signing, decryption, chunk = chunk, answerWithPoint = answerWithPoint, withFingerprints = version == 4)
        }

        fun curve25519(): Made = make { it.generateLegacyEd25519KeyPair() to it.generateLegacyX25519KeyPair() }

        fun rsa(bits: Int = 2048): Made = make { it.generateRsaKeyPair(bits) to it.generateRsaKeyPair(bits) }

        fun p256(): Made = make { it.generateNistP256ECDSAKeyPair() to it.generateNistP256ECDHKeyPair() }

        /** Ed448 and X448 (RFC 9580 algorithms 28 and 26) in a version 4 key. */
        fun curve448(): Made = make { it.generateEd448KeyPair() to it.generateX448KeyPair() }

        /** A version 6 key (RFC 9580) with Ed25519 and X25519. Cards can't hold its fingerprints. */
        fun v6(): Made = make(version = 6) { it.generateEd25519KeyPair() to it.generateX25519KeyPair() }

        private fun make(version: Int = 4, pairs: (org.bouncycastle.openpgp.operator.PGPKeyPairGenerator) -> Pair<PGPKeyPair, PGPKeyPair>): Made {
            val (primary, subkey) = pairs(BcPGPKeyPairGeneratorProvider().get(version, Date()))
            val generator = PGPKeyRingGenerator(
                PGPSignature.POSITIVE_CERTIFICATION, primary, "Card Owner <card@example.test>",
                BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA1),
                PGPSignatureSubpacketGenerator().apply { setKeyFlags(false, KeyFlags.CERTIFY_OTHER or KeyFlags.SIGN_DATA) }.generate(),
                null, BcPGPContentSignerBuilder(primary.publicKey.algorithm, HashAlgorithmTags.SHA256), null,
            )
            generator.addSubKey(
                subkey,
                PGPSignatureSubpacketGenerator().apply { setKeyFlags(false, KeyFlags.ENCRYPT_COMMS or KeyFlags.ENCRYPT_STORAGE) }.generate(),
                null,
            )
            val certificate = generator.generatePublicKeyRing()
            val armored = ByteArrayOutputStream().also { out -> ArmoredOutputStream(out).use(certificate::encode) }.toString("US-ASCII")
            return Made(armored, primary, subkey, version)
        }
    }
}

/** BER-TLV for the pretend card, kept apart from the app's own reader so a mistake in one can't hide in the other. */
private object SoftTlv {
    fun find(data: ByteArray, tag: Int): ByteArray? {
        var i = 0
        while (i < data.size) {
            var t = data[i++].toInt() and 0xFF
            val constructed = t and 0x20 != 0
            if (t and 0x1F == 0x1F) t = (t shl 8) or (data[i++].toInt() and 0xFF)
            var length = data[i++].toInt() and 0xFF
            if (length == 0x81) {
                length = data[i++].toInt() and 0xFF
            } else if (length == 0x82) {
                length = ((data[i++].toInt() and 0xFF) shl 8) or (data[i++].toInt() and 0xFF)
            }
            val value = data.copyOfRange(i, i + length)
            if (t == tag) return value
            if (constructed) find(value, tag)?.let { return it }
            i += length
        }
        return null
    }

    fun encode(tag: Int, value: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        if (tag > 0xFF) out.write(tag shr 8)
        out.write(tag and 0xFF)
        when {
            value.size < 0x80 -> out.write(value.size)
            value.size <= 0xFF -> {
                out.write(0x81)
                out.write(value.size)
            }
            else -> {
                out.write(0x82)
                out.write(value.size shr 8)
                out.write(value.size and 0xFF)
            }
        }
        out.write(value)
        return out.toByteArray()
    }
}
