package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.bcpg.CompressionAlgorithmTags
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPCompressedData
import org.bouncycastle.openpgp.PGPCompressedDataGenerator
import org.bouncycastle.openpgp.PGPEncryptedDataGenerator
import org.bouncycastle.openpgp.PGPEncryptedDataList
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPLiteralData
import org.bouncycastle.openpgp.PGPLiteralDataGenerator
import org.bouncycastle.openpgp.PGPObjectFactory
import org.bouncycastle.openpgp.PGPPBEEncryptedData
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.operator.bc.BcPBEDataDecryptorFactory
import org.bouncycastle.openpgp.operator.bc.BcPBEKeyEncryptionMethodGenerator
import org.bouncycastle.openpgp.operator.bc.BcPGPDataEncryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider
import java.io.ByteArrayInputStream
import java.security.SecureRandom
import java.util.Date

/**
 * Encryption with a passphrase instead of a key, as `gpg --symmetric` does: AES-256 with integrity protection,
 * the passphrase stretched with salted, iterated SHA-256 (the slowest setting) so guessing is slow. Used for
 * backups, which GnuPG can therefore open too.
 */
object PgpPassphrase {
    private const val BUFFER = 1 shl 16
    private const val S2K_COUNT = 0xFF

    fun encrypt(plain: ByteArray, passphrase: CharArray): String {
        val generator = PGPEncryptedDataGenerator(
            BcPGPDataEncryptorBuilder(SymmetricKeyAlgorithmTags.AES_256).setWithIntegrityPacket(true).setSecureRandom(SecureRandom()),
        )
        val sha256 = BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA256)
        generator.addMethod(BcPBEKeyEncryptionMethodGenerator(passphrase, sha256, S2K_COUNT).setSecureRandom(SecureRandom()))
        val armored = PgpArmor.write { armor ->
            generator.open(armor, ByteArray(BUFFER)).use { encrypted ->
                PGPCompressedDataGenerator(CompressionAlgorithmTags.ZLIB).open(encrypted).use { compressed ->
                    PGPLiteralDataGenerator().open(compressed, PGPLiteralData.BINARY, "", plain.size.toLong(), Date()).use { it.write(plain) }
                }
            }
        }
        return String(armored, Charsets.US_ASCII)
    }

    /**
     * Opens what [encrypt] (or `gpg --symmetric`) wrote. Throws [PgpException.WrongPassphrase] when the passphrase
     * doesn't open it, and [PgpException.Malformed] for anything that isn't such a message or fails its check.
     */
    @Suppress("ThrowsCount") // each failure means something different to the person restoring
    fun decrypt(data: ByteArray, passphrase: CharArray): ByteArray {
        val list = runCatching {
            val factory = PGPObjectFactory(PGPUtil.getDecoderStream(ByteArrayInputStream(data)), PgpKeys.fingerprints)
            generateSequence { factory.nextObject() }.filterIsInstance<PGPEncryptedDataList>().firstOrNull()
        }.getOrNull() ?: throw PgpException.Malformed("Not a passphrase-encrypted OpenPGP message")
        val session = list.filterIsInstance<PGPPBEEncryptedData>().firstOrNull()
            ?: throw PgpException.Malformed("Not encrypted with a passphrase")
        if (!session.isIntegrityProtected && !session.isAEAD) throw PgpException.Malformed("The message has no integrity protection")
        val clear = try {
            session.getDataStream(BcPBEDataDecryptorFactory(passphrase, BcPGPDigestCalculatorProvider()))
        } catch (ignored: PGPException) {
            throw PgpException.WrongPassphrase()
        }
        val plain = try {
            literal(clear.readBytes())
        } catch (ignored: Exception) {
            // A wrong passphrase gives garbage that doesn't parse; there is nothing more useful to say.
            throw PgpException.WrongPassphrase()
        }
        if (!session.isAEAD && !session.verify()) throw PgpException.Malformed("The message failed its integrity check")
        return plain
    }

    private fun literal(decrypted: ByteArray): ByteArray {
        var objects = PGPObjectFactory(decrypted, PgpKeys.fingerprints)
        while (true) {
            when (val next = objects.nextObject() ?: throw PgpException.Malformed("Empty message")) {
                is PGPCompressedData -> objects = PGPObjectFactory(next.dataStream, PgpKeys.fingerprints)
                is PGPLiteralData -> return next.inputStream.readBytes()
                else -> Unit
            }
        }
    }
}
