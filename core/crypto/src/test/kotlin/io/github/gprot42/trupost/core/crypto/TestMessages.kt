package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.bcpg.ArmoredOutputStream
import org.bouncycastle.bcpg.CompressionAlgorithmTags
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPCompressedDataGenerator
import org.bouncycastle.openpgp.PGPEncryptedDataGenerator
import org.bouncycastle.openpgp.PGPLiteralData
import org.bouncycastle.openpgp.PGPLiteralDataGenerator
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureGenerator
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyEncryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDataEncryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyKeyEncryptionMethodGenerator
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Date

/** Messages and keys that [Pgp] itself never writes, built by hand so the reading side can be tested against them. */
internal object TestMessages {
    fun dearmor(armored: ByteArray): ByteArray = PGPUtil.getDecoderStream(ByteArrayInputStream(armored)).readBytes()

    private fun armor(body: (OutputStream) -> Unit): String {
        val bytes = ByteArrayOutputStream()
        ArmoredOutputStream(bytes).use(body)
        return bytes.toString("US-ASCII")
    }

    private fun publicRing(armored: String): PGPPublicKeyRing = PgpKeys.publicRings(armored.toByteArray()).single()

    private fun secretRing(armored: String): PGPSecretKeyRing = PgpKeys.secretRings(armored.toByteArray()).single()

    /** An armored message to one recipient, with each safety feature optional and the signature over [signedBytes]. */
    @Suppress("LongParameterList")
    fun build(
        plain: ByteArray,
        recipient: String,
        signer: String? = null,
        signedBytes: ByteArray = plain,
        integrity: Boolean = true,
        compress: Boolean = true,
        hideRecipient: Boolean = false,
    ): ByteArray {
        val cipher = BcPGPDataEncryptorBuilder(SymmetricKeyAlgorithmTags.AES_256).setWithIntegrityPacket(integrity)
        val encryptor = PGPEncryptedDataGenerator(cipher)
        val key = PgpKeys.encryptionKey(publicRing(recipient))!!
        encryptor.addMethod(BcPublicKeyKeyEncryptionMethodGenerator(key).setUseWildcardRecipient(hideRecipient))
        val signature = signer?.let {
            val secret = secretRing(it).secretKey
            val content = BcPGPContentSignerBuilder(secret.publicKey.algorithm, HashAlgorithmTags.SHA256)
            PGPSignatureGenerator(content, secret.publicKey).apply { init(PGPSignature.BINARY_DOCUMENT, secret.extractPrivateKey(null)) }
        }
        return armor { armored ->
            encryptor.open(armored, ByteArray(4096)).use { encrypted ->
                val algorithm = if (compress) CompressionAlgorithmTags.ZIP else CompressionAlgorithmTags.UNCOMPRESSED
                PGPCompressedDataGenerator(algorithm).open(encrypted).use { out ->
                    signature?.generateOnePassVersion(false)?.encode(out)
                    PGPLiteralDataGenerator().open(out, PGPLiteralData.BINARY, "", plain.size.toLong(), Date()).use { it.write(plain) }
                    signature?.update(signedBytes)
                    signature?.generate()?.encode(out)
                }
            }
        }.toByteArray()
    }

    /** The same secret key as GnuPG would export it: locked with a passphrase. */
    fun withPassphrase(secretArmored: String, passphrase: CharArray): String {
        val sha1 = BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA1)
        val encryptor = BcPBESecretKeyEncryptorBuilder(SymmetricKeyAlgorithmTags.AES_256, sha1).build(passphrase)
        val locked = PGPSecretKeyRing.copyWithNewPassword(secretRing(secretArmored), null, encryptor)
        return armor(locked::encode)
    }

    /** Only the primary (signing) key and its user IDs. */
    fun withoutSubkeys(publicArmored: String): String {
        val ring = publicRing(publicArmored)
        return armor(PGPPublicKeyRing(listOf(ring.publicKey))::encode)
    }

    /** The victim's primary key with somebody else's encryption subkey attached in place of their own. */
    fun withForeignSubkey(victim: String, attacker: String): String {
        val foreign = publicRing(attacker).publicKeys.asSequence().first { !it.isMasterKey }
        return armor(PGPPublicKeyRing(listOf(publicRing(victim).publicKey, foreign))::encode)
    }
}
