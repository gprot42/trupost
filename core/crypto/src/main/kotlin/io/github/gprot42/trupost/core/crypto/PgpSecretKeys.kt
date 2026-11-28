package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.bcpg.CompressionAlgorithmTags
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyPacket
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.bcpg.sig.Features
import org.bouncycastle.bcpg.sig.KeyFlags
import org.bouncycastle.crypto.generators.RSAKeyPairGenerator
import org.bouncycastle.crypto.params.RSAKeyGenerationParameters
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPKeyRingGenerator
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureSubpacketGenerator
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyDecryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyEncryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider
import org.bouncycastle.openpgp.operator.bc.BcPGPKeyPair
import java.math.BigInteger
import java.security.SecureRandom
import java.util.Date

/** Making secret keys, and taking the passphrase off ones made elsewhere. */
internal object PgpSecretKeys {
    private const val RSA_BITS = 3072
    private const val PRIME_CERTAINTY = 12

    /** OpenPGP's coded iteration count; 0xFF is the largest (about 65 million bytes hashed per guess). */
    private const val S2K_COUNT = 0xFF

    fun generated(ring: PGPSecretKeyRing): PgpGeneratedKey {
        val certificate = ring.toCertificate()
        return PgpGeneratedKey(
            secretArmored = String(PgpArmor.write(ring::encode), Charsets.US_ASCII),
            publicArmored = String(PgpArmor.write(certificate::encode), Charsets.US_ASCII),
            info = PgpKeys.info(certificate, isSecret = true),
        )
    }

    /** RSA 3072: a primary key that certifies and signs, and one encryption subkey. No passphrase, no expiry. */
    fun generate(userId: String): PGPSecretKeyRing {
        val rsa = RSAKeyPairGenerator()
        rsa.init(RSAKeyGenerationParameters(BigInteger.valueOf(0x10001), SecureRandom(), RSA_BITS, PRIME_CERTAINTY))
        val now = Date()
        val algorithm = PublicKeyAlgorithmTags.RSA_GENERAL
        val primary = BcPGPKeyPair(PublicKeyPacket.VERSION_4, algorithm, rsa.generateKeyPair(), now)
        val subkey = BcPGPKeyPair(PublicKeyPacket.VERSION_4, algorithm, rsa.generateKeyPair(), now)

        val primaryPackets = PGPSignatureSubpacketGenerator().apply {
            setKeyFlags(false, KeyFlags.CERTIFY_OTHER or KeyFlags.SIGN_DATA)
            setPreferredSymmetricAlgorithms(
                false,
                intArrayOf(SymmetricKeyAlgorithmTags.AES_256, SymmetricKeyAlgorithmTags.AES_192, SymmetricKeyAlgorithmTags.AES_128),
            )
            setPreferredHashAlgorithms(false, intArrayOf(HashAlgorithmTags.SHA512, HashAlgorithmTags.SHA256))
            setPreferredCompressionAlgorithms(
                false,
                intArrayOf(CompressionAlgorithmTags.ZLIB, CompressionAlgorithmTags.ZIP, CompressionAlgorithmTags.UNCOMPRESSED),
            )
            setFeature(false, Features.FEATURE_MODIFICATION_DETECTION)
        }
        val subkeyPackets = PGPSignatureSubpacketGenerator().apply { setKeyFlags(false, PgpKeys.ENCRYPT) }

        val generator = PGPKeyRingGenerator(
            PGPSignature.POSITIVE_CERTIFICATION,
            primary,
            userId,
            BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA1),
            primaryPackets.generate(),
            null,
            BcPGPContentSignerBuilder(algorithm, HashAlgorithmTags.SHA256),
            null,
        )
        generator.addSubKey(subkey, subkeyPackets.generate(), null)
        return generator.generateSecretKeyRing()
    }

    /**
     * The same key locked with [passphrase], for a backup that is safe to keep in a file: AES-256, with the
     * passphrase stretched (salted, iterated) so guessing is slow.
     */
    fun withPassphrase(ring: PGPSecretKeyRing, passphrase: CharArray): PGPSecretKeyRing {
        val sha256 = BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA256)
        val encryptor = BcPBESecretKeyEncryptorBuilder(SymmetricKeyAlgorithmTags.AES_256, sha256, S2K_COUNT).build(passphrase)
        return PGPSecretKeyRing.copyWithNewPassword(ring, null, encryptor)
    }

    /** True for keys whose private half is locked with a passphrase (and not merely absent, as on smartcard stubs). */
    fun isLocked(key: PGPSecretKey): Boolean = !key.isPrivateKeyEmpty && key.s2KUsage != 0

    fun withoutPassphrase(ring: PGPSecretKeyRing, passphrase: CharArray?): PGPSecretKeyRing {
        if (ring.secretKeys.asSequence().none(::isLocked)) return ring
        val decryptor = BcPBESecretKeyDecryptorBuilder(BcPGPDigestCalculatorProvider()).build(passphrase ?: CharArray(0))
        return try {
            PGPSecretKeyRing.copyWithNewPassword(ring, decryptor, null)
        } catch (ignored: PGPException) {
            // A wrong passphrase shows up as a failed checksum over the unlocked key; there is nothing more to tell.
            throw PgpException.WrongPassphrase()
        }
    }
}
